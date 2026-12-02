package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"strings"
	"syscall"
	"time"

	"autoclaw2api/internal/accounts"
	"autoclaw2api/internal/banner"
	"autoclaw2api/internal/config"
	"autoclaw2api/internal/gateway"
	"autoclaw2api/internal/logging"
	"autoclaw2api/internal/mihomo"
	"autoclaw2api/internal/proxypool"
	"autoclaw2api/internal/scheduler"
)

func configureAndroidDNS() {
	raw := strings.TrimSpace(os.Getenv("AUTOCLAW_DNS_SERVERS"))
	if raw == "" {
		return
	}
	parts := strings.Split(raw, ",")
	servers := make([]string, 0, len(parts))
	for _, p := range parts {
		s := strings.TrimSpace(p)
		if s == "" {
			continue
		}
		if _, _, err := net.SplitHostPort(s); err != nil {
			s = net.JoinHostPort(s, "53")
		}
		servers = append(servers, s)
	}
	if len(servers) == 0 {
		return
	}
	dialer := &net.Dialer{Timeout: 4 * time.Second}
	net.DefaultResolver = &net.Resolver{
		PreferGo: true,
		Dial: func(ctx context.Context, network, address string) (net.Conn, error) {
			var lastErr error
			for _, srv := range servers {
				conn, err := dialer.DialContext(ctx, network, srv)
				if err == nil {
					return conn, nil
				}
				lastErr = err
			}
			return nil, lastErr
		},
	}
}

func main() {
	configureAndroidDNS()

	cfgPath := flag.String("config", "config.json", "path to config.json")
	listenOverride := flag.String("listen", "", "override listen address")
	flag.Parse()

	cfgMgr, err := config.Load(*cfgPath)
	if err != nil {
		fmt.Fprintf(os.Stderr, "load config failed: %v\n", err)
		os.Exit(1)
	}

	if addr := strings.TrimSpace(*listenOverride); addr != "" {
		if _, err := cfgMgr.Update(func(c *config.Config) error {
			c.Listen = addr
			return nil
		}); err != nil {
			fmt.Fprintf(os.Stderr, "apply listen override failed: %v\n", err)
		}
	}

	cfg := cfgMgr.Get()
	logger := logging.New(cfg.LogLevel, 1000)

	cfgMgr.OnChange(func(next config.Config) {
		logger.SetLevel(next.LogLevel)
	})

	baseDir := filepath.Dir(cfgMgr.Path())
	if baseDir == "" || baseDir == "." {
		if wd, wdErr := os.Getwd(); wdErr == nil {
			baseDir = wd
		}
	}

	proxyMgr, err := proxypool.NewManager(cfg.DataDir, cfg.Proxy, logger)
	if err != nil {
		logger.Error("Startup", "init proxy pool failed: %v", err)
		os.Exit(1)
	}

	mihomoMgr, err := mihomo.NewManager(baseDir, cfg.DataDir, logger)
	if err != nil {
		logger.Warn("Startup", "init mihomo manager failed: %v", err)
	} else {
		proxyMgr.SetMihomoResolver(mihomoMgr)
	}

	pool, err := accounts.NewPool(cfgMgr, logger)
	if err != nil {
		logger.Error("Startup", "init accounts pool failed: %v", err)
		os.Exit(1)
	}

	router := accounts.NewRouter(cfgMgr, pool, proxyMgr, logger)
	sched := scheduler.New(cfgMgr, pool, router, proxyMgr, logger)
	gw := gateway.NewServer(cfgMgr, pool, router, proxyMgr, sched, logger)
	if mihomoMgr != nil {
		gw.SetMihomoManager(mihomoMgr)
	}

	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()

	proxyMgr.Start(ctx)
	if mihomoMgr != nil {
		mihomoMgr.Start(ctx)
		defer mihomoMgr.Stop()
	}
	sched.Start(ctx)

	go func() {
		syncCtx, cancel := context.WithTimeout(ctx, 25*time.Second)
		defer cancel()
		router.RefreshAllModels(syncCtx)
	}()

	listenAddr := strings.TrimSpace(*listenOverride)
	if listenAddr == "" {
		listenAddr = cfg.Listen
	}
	if listenAddr == "" {
		listenAddr = "0.0.0.0:8080"
	}

	stats := pool.Stats()
	port := cfg.ListenPort()
	if _, p, splitErr := net.SplitHostPort(listenAddr); splitErr == nil && p != "" {
		port = p
	}
	banner.Print(os.Stdout, banner.Info{
		ListenAddr:     listenAddr,
		Port:           port,
		ReadyTotal:     stats.ReadyTotal,
		ReadyCN:        stats.ReadyCN,
		ReadyGlobal:    stats.ReadyGlobal,
		CheckinEnabled: cfg.Checkin.Enabled,
		CheckinTime:    cfg.Checkin.Time,
		Version:        config.Version,
	})

	httpSrv := &http.Server{
		Addr:              listenAddr,
		Handler:           gw.Handler(),
		ReadHeaderTimeout: 30 * time.Second,
	}

	errCh := make(chan error, 1)
	go func() {
		logger.Info("Gateway", "listening on %s", listenAddr)
		if err := httpSrv.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
			errCh <- err
		}
		close(errCh)
	}()

	select {
	case <-ctx.Done():
		logger.Info("Gateway", "shutting down...")
		shutCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		_ = httpSrv.Shutdown(shutCtx)
	case err := <-errCh:
		if err != nil {
			logger.Error("Gateway", "server exited with error: %v", err)
			os.Exit(1)
		}
	}
}
