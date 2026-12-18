use std::path::Path;
use std::sync::{Arc, RwLock};

use dashmap::DashSet;
use rustls::ClientConfig;

use crate::breakpoint::BreakpointManager;
use crate::ca::CaManager;
use crate::config::CaptureConfig;
use crate::iptables::IptablesManager;
use crate::rules::RuleManager;
use crate::sessions::SessionManager;
use crate::store::{FlowStore, MAX_FLOWS};
use crate::upstream::{build_insecure_tls_config, build_strict_tls_config, DialOptions};

pub struct AppState {
    pub proxy_port: u16,
    pub api_port: u16,
    pub capture: RwLock<CaptureConfig>,
    pub store: FlowStore,
    pub sessions: SessionManager,
    pub ca: CaManager,
    pub iptables: IptablesManager,
    pub rules: RuleManager,
    pub breakpoints: BreakpointManager,
    pub upstream_tls: Arc<ClientConfig>,
    pub upstream_tls_insecure: Arc<ClientConfig>,
    /// Hosts automatically bypassed for the current capture session after a client-side TLS cert rejection.
    pub auto_bypass_hosts: DashSet<String>,
}

impl AppState {
    pub fn new(
        proxy_port: u16,
        api_port: u16,
        data_dir: &Path,
        ca: CaManager,
        iptables: IptablesManager,
    ) -> Arc<Self> {
        Arc::new(Self {
            proxy_port,
            api_port,
            capture: RwLock::new(CaptureConfig::default()),
            store: FlowStore::new(MAX_FLOWS),
            sessions: SessionManager::load_or_create(data_dir),
            ca,
            iptables,
            rules: RuleManager::load_or_create(data_dir),
            breakpoints: BreakpointManager::load_or_create(data_dir),
            upstream_tls: build_strict_tls_config(),
            upstream_tls_insecure: build_insecure_tls_config(),
            auto_bypass_hosts: DashSet::new(),
        })
    }

    pub fn dial_options(&self) -> DialOptions {
        let cfg = self.capture.read().unwrap();
        DialOptions {
            upstream_proxy: cfg.upstream_proxy.clone(),
            host_mappings: cfg.host_mappings.clone(),
            ignore_upstream_tls_errors: cfg.ignore_upstream_tls_errors,
        }
    }
}
