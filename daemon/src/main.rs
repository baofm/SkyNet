mod api;
mod breakpoint;
mod ca;
mod config;
mod iptables;
mod proc_uid;
mod proxy;
mod rules;
mod sessions;
mod state;
mod store;
mod upstream;

use std::sync::Arc;

use anyhow::Result;
use clap::Parser;
use tracing_subscriber::EnvFilter;

use crate::ca::CaManager;
use crate::config::{CliArgs, DAEMON_VERSION};
use crate::iptables::IptablesManager;
use crate::state::AppState;

#[tokio::main]
async fn main() -> Result<()> {
    #[allow(deprecated)]
    let _ = rustls::crypto::ring::default_provider().install_default();

    let env_filter =
        EnvFilter::try_from_default_env().unwrap_or_else(|_| EnvFilter::new("info"));
    tracing_subscriber::fmt()
        .with_env_filter(env_filter)
        .with_target(false)
        .init();

    let args = CliArgs::parse();
    tracing::info!(
        "Starting skynet-daemon v{} (proxy=127.0.0.1:{}, api=127.0.0.1:{}, data_dir={}, manage_iptables={})",
        DAEMON_VERSION,
        args.proxy_port,
        args.api_port,
        args.data_dir.display(),
        args.manage_iptables
    );

    let ca = CaManager::load_or_create(&args.data_dir)?;
    let ca_info = ca.info();
    tracing::info!(
        "Local Root CA ready: {} (hash={}, sha256={})",
        ca_info.cert_path,
        ca_info.subject_hash_name,
        ca_info.sha256_fingerprint
    );

    let iptables = IptablesManager::new(args.manage_iptables, args.proxy_port, args.api_port);
    if iptables.is_enabled() {
        // Watchdog startup cleanup: clear any stale rules left by a prior hard kill
        let _ = iptables.cleanup();
    }

    let state = AppState::new(args.proxy_port, args.api_port, &args.data_dir, ca, iptables);

    let proxy_state = Arc::clone(&state);
    let proxy_handle = tokio::spawn(async move {
        if let Err(err) = proxy::run_proxy_server(proxy_state).await {
            tracing::error!("Proxy server terminated: {err:#}");
        }
    });

    let api_state = Arc::clone(&state);
    let api_handle = tokio::spawn(async move {
        if let Err(err) = api::run_api_server(api_state).await {
            tracing::error!("Control API server terminated: {err:#}");
        }
    });

    wait_for_shutdown_signal().await;
    tracing::info!("Shutdown signal received, cleaning up iptables and exiting...");

    if let Err(err) = state.iptables.cleanup() {
        tracing::error!("Error cleaning up iptables on shutdown: {err:#}");
    }

    proxy_handle.abort();
    api_handle.abort();
    Ok(())
}

async fn wait_for_shutdown_signal() {
    #[cfg(unix)]
    {
        use tokio::signal::unix::{signal, SignalKind};
        let mut sigterm =
            signal(SignalKind::terminate()).expect("failed to register SIGTERM handler");
        let mut sighup = signal(SignalKind::hangup()).expect("failed to register SIGHUP handler");

        tokio::select! {
            _ = tokio::signal::ctrl_c() => {
                tracing::info!("Received SIGINT / Ctrl+C");
            }
            _ = sigterm.recv() => {
                tracing::info!("Received SIGTERM");
            }
            _ = sighup.recv() => {
                tracing::info!("Received SIGHUP");
            }
        }
    }

    #[cfg(not(unix))]
    {
        let _ = tokio::signal::ctrl_c().await;
        tracing::info!("Received Ctrl+C");
    }
}
