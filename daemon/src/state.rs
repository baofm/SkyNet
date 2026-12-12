use std::path::Path;
use std::sync::{Arc, RwLock};

use dashmap::DashSet;
use rustls::{ClientConfig, RootCertStore};

use crate::breakpoint::BreakpointManager;
use crate::ca::CaManager;
use crate::config::CaptureConfig;
use crate::iptables::IptablesManager;
use crate::rules::RuleManager;
use crate::store::{FlowStore, MAX_FLOWS};

pub struct AppState {
    pub proxy_port: u16,
    pub api_port: u16,
    pub capture: RwLock<CaptureConfig>,
    pub store: FlowStore,
    pub ca: CaManager,
    pub iptables: IptablesManager,
    pub rules: RuleManager,
    pub breakpoints: BreakpointManager,
    pub upstream_tls: Arc<ClientConfig>,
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
        let mut root_store = RootCertStore::empty();
        root_store.extend(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());

        let mut tls_cfg = ClientConfig::builder()
            .with_root_certificates(root_store)
            .with_no_client_auth();
        tls_cfg.alpn_protocols = vec![b"h2".to_vec(), b"http/1.1".to_vec()];

        Arc::new(Self {
            proxy_port,
            api_port,
            capture: RwLock::new(CaptureConfig::default()),
            store: FlowStore::new(MAX_FLOWS),
            ca,
            iptables,
            rules: RuleManager::load_or_create(data_dir),
            breakpoints: BreakpointManager::load_or_create(data_dir),
            upstream_tls: Arc::new(tls_cfg),
            auto_bypass_hosts: DashSet::new(),
        })
    }
}
