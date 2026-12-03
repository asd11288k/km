package gateway

import (
	"context"
	"fmt"
	"html"
	"net"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"

	"autoclaw2api/internal/accounts"
	"autoclaw2api/internal/protocol"
)

type loopbackOutcome struct {
	done   chan struct{}
	status int
	ok     bool
	title  string
	detail string
}

var (
	loopbackMu       sync.Mutex
	loopbackSession  = map[string]string{}           // port -> latest sessionID
	loopbackStarted  = map[string]bool{}             // port -> listener active
	loopbackResults  = map[string]*loopbackOutcome{} // code -> cached outcome
)

func (s *Server) startOAuthLoopbackListener(sessionID, navigateURI string) {
	u, err := url.Parse(strings.TrimSpace(navigateURI))
	if err != nil {
		return
	}
	port := strings.TrimSpace(u.Port())
	if port == "" {
		return
	}

	loopbackMu.Lock()
	loopbackSession[port] = sessionID
	already := loopbackStarted[port]
	if !already {
		loopbackStarted[port] = true
	}
	loopbackMu.Unlock()

	if already {
		return
	}

	ln, err := net.Listen("tcp", "127.0.0.1:"+port)
	if err != nil {
		loopbackMu.Lock()
		delete(loopbackStarted, port)
		loopbackMu.Unlock()
		if s.logger != nil {
			s.logger.Warn("OAuth", "启动本地回环回调监听 127.0.0.1:%s 失败: %v", port, err)
		}
		return
	}

	mux := http.NewServeMux()
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		if !strings.HasPrefix(r.URL.Path, "/auth/callback-") {
			http.NotFound(w, r)
			return
		}
		q := r.URL.Query()
		code := strings.TrimSpace(q.Get("code"))
		state := strings.TrimSpace(q.Get("state"))
		if code == "" {
			renderLoopbackHTML(w, http.StatusBadRequest, false, "回调缺少 code 参数", "请返回 AutoClawProxy 重新发起授权。")
			return
		}

		// Deduplicate browser preloads / reloads for the exact same one-time code
		loopbackMu.Lock()
		if existing, hit := loopbackResults[code]; hit {
			loopbackMu.Unlock()
			<-existing.done
			renderLoopbackHTML(w, existing.status, existing.ok, existing.title, existing.detail)
			return
		}
		outcome := &loopbackOutcome{done: make(chan struct{})}
		loopbackResults[code] = outcome
		sid := loopbackSession[port]
		loopbackMu.Unlock()

		finish := func(status int, ok bool, title, detail string) {
			outcome.status = status
			outcome.ok = ok
			outcome.title = title
			outcome.detail = detail
			close(outcome.done)
			renderLoopbackHTML(w, status, ok, title, detail)
		}

		s.oauthMu.Lock()
		sess, ok := s.oauthSessions[sid]
		s.oauthMu.Unlock()
		if !ok || time.Now().After(sess.ExpiresAt) {
			finish(http.StatusBadRequest, false, "登录会话不存在或已过期", "请切回 AutoClawProxy 重新点击 Zai 网页登录获取授权链接。")
			return
		}

		baseURL := s.baseURLFor(protocol.RegionGlobal)
		client, _, _, _, usedExit, errClient := s.resolveLoginExit(
			sess.ExitMode, sess.ProxyID, sess.MihomoNode, string(protocol.RegionGlobal), false, 20*time.Second,
		)
		if errClient != nil {
			finish(http.StatusBadGateway, false, "国际区登录出口不可用", errClient.Error())
			return
		}

		data, err := protocol.ExchangeOAuthCode(r.Context(), client, baseURL, sess.Provider, code, state, sess.NavigateURI, sess.DeviceID)
		if err != nil {
			if s.logger != nil {
				s.logger.Warn("OAuth", "本地回环自动换票失败（%s，出口：%s）: %v", strings.ToUpper(string(sess.Provider)), usedExit, err)
			}
			finish(http.StatusBadRequest, false, "国际服换票失败", err.Error()+"（上游拒绝了本次换票，通常与当前节点 IP 或 Z.AI 账号状态有关，可尝试更换干净海外节点或重新发起授权）")
			return
		}

		s.oauthMu.Lock()
		delete(s.oauthSessions, sid)
		s.oauthMu.Unlock()

		cred := &accounts.Credential{
			Region:       protocol.RegionGlobal,
			AccessToken:  data.AccessToken,
			RefreshToken: data.RefreshToken,
			ExpiresAt:    data.ExpiresAt,
			UserID:       data.UserID,
			UserName:     data.UserName,
			DeviceID:     data.DeviceID,
		}
		view, err := s.pool.SaveCredential(cred, nil)
		if err != nil {
			finish(http.StatusInternalServerError, false, "保存凭证失败", err.Error())
			return
		}
		if s.logger != nil {
			s.logger.Info("OAuth", "本地回环自动换票成功：账号 %s 已入池（出口：%s）", view.ID, usedExit)
		}
		go func() {
			ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
			defer cancel()
			s.router.RefreshAllModels(ctx)
		}()

		label := view.UserName
		if strings.TrimSpace(label) == "" {
			label = view.ID
		}
		finish(http.StatusOK, true, "国际服账号登录成功！", fmt.Sprintf("账号 %s 已自动加入 AutoClawProxy，现在可以直接切回 App 刷新查看。", label))
	})

	srv := &http.Server{
		Handler:           mux,
		ReadHeaderTimeout: 15 * time.Second,
	}
	go func() {
		_ = srv.Serve(ln)
	}()
}

func renderLoopbackHTML(w http.ResponseWriter, status int, ok bool, title, detail string) {
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.WriteHeader(status)
	accent := "#ef4444"
	icon := "❌"
	if ok {
		accent = "#10b981"
		icon = "✅"
	}
	_, _ = fmt.Fprintf(w, `<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>%s</title>
<style>body{margin:0;background:#0b1220;color:#e2e8f0;font-family:system-ui,sans-serif;display:flex;align-items:center;justify-content:center;min-height:100vh;padding:20px}
.card{max-width:420px;width:100%%;background:#111827;border:1px solid %s;border-radius:14px;padding:24px;text-align:center}
h2{margin:8px 0 12px;color:%s;font-size:20px}p{margin:0;color:#cbd5e1;font-size:14px;line-height:1.6;word-break:break-word}</style></head>
<body><div class="card"><div style="font-size:36px">%s</div><h2>%s</h2><p>%s</p></div></body></html>`,
		html.EscapeString(title), accent, accent, icon, html.EscapeString(title), html.EscapeString(detail))
}
