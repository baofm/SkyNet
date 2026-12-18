use std::process::Command;

use anyhow::Result;

use crate::config::{CaptureConfig, CaptureMode, PortMode};

const NAT_CHAIN: &str = "SKYNET_OUTPUT";
const QUIC_CHAIN: &str = "SKYNET_QUIC";

pub struct IptablesManager {
    enabled: bool,
    proxy_port: u16,
    api_port: u16,
}

impl IptablesManager {
    pub fn new(enabled: bool, proxy_port: u16, api_port: u16) -> Self {
        Self {
            enabled,
            proxy_port,
            api_port,
        }
    }

    pub fn is_enabled(&self) -> bool {
        self.enabled
    }

    /// Build the ordered list of `iptables` (IPv4) argument vectors for NAT REDIRECT rules.
    /// Extracted as a pure helper so rule generation can be unit-tested on any platform.
    pub fn build_nat_commands(&self, cfg: &CaptureConfig, own_uid: u32) -> Vec<Vec<String>> {
        self.build_nat_commands_for_family(cfg, own_uid, false)
    }

    /// Build the ordered list of `ip6tables` (IPv6) argument vectors for NAT REDIRECT rules.
    pub fn build_nat6_commands(&self, cfg: &CaptureConfig, own_uid: u32) -> Vec<Vec<String>> {
        self.build_nat_commands_for_family(cfg, own_uid, true)
    }

    fn build_nat_commands_for_family(
        &self,
        cfg: &CaptureConfig,
        own_uid: u32,
        ipv6: bool,
    ) -> Vec<Vec<String>> {
        let mut cmds: Vec<Vec<String>> = Vec::new();
        let port_str = self.proxy_port.to_string();
        let api_port_str = self.api_port.to_string();
        let own_uid_str = own_uid.to_string();
        let loopback = if ipv6 { "::1/128" } else { "127.0.0.0/8" };

        let push = |cmds: &mut Vec<Vec<String>>, args: &[&str]| {
            cmds.push(args.iter().map(|s| s.to_string()).collect());
        };

        // 1. Setup NAT SKYNET_OUTPUT chain
        push(&mut cmds, &["-t", "nat", "-N", NAT_CHAIN]);
        // Never intercept loopback traffic
        push(
            &mut cmds,
            &["-t", "nat", "-A", NAT_CHAIN, "-d", loopback, "-j", "RETURN"],
        );
        // Never intercept root (uid 0) or the daemon's own outbound connections
        push(
            &mut cmds,
            &["-t", "nat", "-A", NAT_CHAIN, "-m", "owner", "--uid-owner", "0", "-j", "RETURN"],
        );
        if own_uid != 0 {
            push(
                &mut cmds,
                &[
                    "-t",
                    "nat",
                    "-A",
                    NAT_CHAIN,
                    "-m",
                    "owner",
                    "--uid-owner",
                    &own_uid_str,
                    "-j",
                    "RETURN",
                ],
            );
        }
        // Never intercept traffic destined to the proxy or control API ports
        push(
            &mut cmds,
            &[
                "-t",
                "nat",
                "-A",
                NAT_CHAIN,
                "-p",
                "tcp",
                "--dport",
                &port_str,
                "-j",
                "RETURN",
            ],
        );
        push(
            &mut cmds,
            &[
                "-t",
                "nat",
                "-A",
                NAT_CHAIN,
                "-p",
                "tcp",
                "--dport",
                &api_port_str,
                "-j",
                "RETURN",
            ],
        );

        let target_ports: Option<Vec<String>> = match cfg.port_mode {
            PortMode::Standard => Some(vec!["80".to_string(), "443".to_string()]),
            PortMode::Custom => {
                let mut seen = Vec::new();
                for &p in &cfg.custom_ports {
                    if p >= 1 && p != self.proxy_port && p != self.api_port && !seen.contains(&p) {
                        seen.push(p);
                    }
                }
                Some(seen.into_iter().map(|p| p.to_string()).collect())
            }
            PortMode::All => None,
        };

        match cfg.mode {
            CaptureMode::Whitelist => {
                for uid in &cfg.target_uids {
                    if *uid == own_uid || *uid == 0 {
                        continue;
                    }
                    let u = uid.to_string();
                    match &target_ports {
                        Some(ports) => {
                            for dport in ports {
                                push(
                                    &mut cmds,
                                    &[
                                        "-t",
                                        "nat",
                                        "-A",
                                        NAT_CHAIN,
                                        "-p",
                                        "tcp",
                                        "--dport",
                                        dport,
                                        "-m",
                                        "owner",
                                        "--uid-owner",
                                        &u,
                                        "-j",
                                        "REDIRECT",
                                        "--to-ports",
                                        &port_str,
                                    ],
                                );
                            }
                        }
                        None => {
                            push(
                                &mut cmds,
                                &[
                                    "-t",
                                    "nat",
                                    "-A",
                                    NAT_CHAIN,
                                    "-p",
                                    "tcp",
                                    "-m",
                                    "owner",
                                    "--uid-owner",
                                    &u,
                                    "-j",
                                    "REDIRECT",
                                    "--to-ports",
                                    &port_str,
                                ],
                            );
                        }
                    }
                }
            }
            CaptureMode::Blacklist => {
                for uid in &cfg.target_uids {
                    let u = uid.to_string();
                    push(
                        &mut cmds,
                        &[
                            "-t",
                            "nat",
                            "-A",
                            NAT_CHAIN,
                            "-m",
                            "owner",
                            "--uid-owner",
                            &u,
                            "-j",
                            "RETURN",
                        ],
                    );
                }
                match &target_ports {
                    Some(ports) => {
                        for dport in ports {
                            push(
                                &mut cmds,
                                &[
                                    "-t",
                                    "nat",
                                    "-A",
                                    NAT_CHAIN,
                                    "-p",
                                    "tcp",
                                    "--dport",
                                    dport,
                                    "-j",
                                    "REDIRECT",
                                    "--to-ports",
                                    &port_str,
                                ],
                            );
                        }
                    }
                    None => {
                        push(
                            &mut cmds,
                            &[
                                "-t",
                                "nat",
                                "-A",
                                NAT_CHAIN,
                                "-p",
                                "tcp",
                                "-j",
                                "REDIRECT",
                                "--to-ports",
                                &port_str,
                            ],
                        );
                    }
                }
            }
            CaptureMode::All => match &target_ports {
                Some(ports) => {
                    for dport in ports {
                        push(
                            &mut cmds,
                            &[
                                "-t",
                                "nat",
                                "-A",
                                NAT_CHAIN,
                                "-p",
                                "tcp",
                                "--dport",
                                dport,
                                "-j",
                                "REDIRECT",
                                "--to-ports",
                                &port_str,
                            ],
                        );
                    }
                }
                None => {
                    push(
                        &mut cmds,
                        &[
                            "-t",
                            "nat",
                            "-A",
                            NAT_CHAIN,
                            "-p",
                            "tcp",
                            "-j",
                            "REDIRECT",
                            "--to-ports",
                            &port_str,
                        ],
                    );
                }
            },
        }

        // Hook SKYNET_OUTPUT into nat OUTPUT
        push(
            &mut cmds,
            &["-t", "nat", "-I", "OUTPUT", "1", "-p", "tcp", "-j", NAT_CHAIN],
        );

        cmds
    }

    /// Build the ordered list of QUIC (UDP/443 DROP) commands for IPv4 (`ipv6=false`) or IPv6 (`ipv6=true`).
    pub fn build_quic_commands_for_family(
        &self,
        cfg: &CaptureConfig,
        own_uid: u32,
        ipv6: bool,
    ) -> Vec<Vec<String>> {
        let mut cmds: Vec<Vec<String>> = Vec::new();
        let own_uid_str = own_uid.to_string();
        let loopback = if ipv6 { "::1/128" } else { "127.0.0.0/8" };

        let push = |cmds: &mut Vec<Vec<String>>, args: &[&str]| {
            cmds.push(args.iter().map(|s| s.to_string()).collect());
        };

        push(&mut cmds, &["-t", "filter", "-N", QUIC_CHAIN]);
        push(
            &mut cmds,
            &["-t", "filter", "-A", QUIC_CHAIN, "-d", loopback, "-j", "RETURN"],
        );
        push(
            &mut cmds,
            &[
                "-t",
                "filter",
                "-A",
                QUIC_CHAIN,
                "-m",
                "owner",
                "--uid-owner",
                &own_uid_str,
                "-j",
                "RETURN",
            ],
        );

        match cfg.mode {
            CaptureMode::Whitelist => {
                for uid in &cfg.target_uids {
                    if *uid == own_uid {
                        continue;
                    }
                    let u = uid.to_string();
                    push(
                        &mut cmds,
                        &[
                            "-t",
                            "filter",
                            "-A",
                            QUIC_CHAIN,
                            "-p",
                            "udp",
                            "--dport",
                            "443",
                            "-m",
                            "owner",
                            "--uid-owner",
                            &u,
                            "-j",
                            "DROP",
                        ],
                    );
                }
            }
            CaptureMode::Blacklist => {
                for uid in &cfg.target_uids {
                    let u = uid.to_string();
                    push(
                        &mut cmds,
                        &[
                            "-t",
                            "filter",
                            "-A",
                            QUIC_CHAIN,
                            "-m",
                            "owner",
                            "--uid-owner",
                            &u,
                            "-j",
                            "RETURN",
                        ],
                    );
                }
                push(
                    &mut cmds,
                    &[
                        "-t",
                        "filter",
                        "-A",
                        QUIC_CHAIN,
                        "-p",
                        "udp",
                        "--dport",
                        "443",
                        "-j",
                        "DROP",
                    ],
                );
            }
            CaptureMode::All => {
                push(
                    &mut cmds,
                    &[
                        "-t",
                        "filter",
                        "-A",
                        QUIC_CHAIN,
                        "-p",
                        "udp",
                        "--dport",
                        "443",
                        "-j",
                        "DROP",
                    ],
                );
            }
        }

        push(
            &mut cmds,
            &["-t", "filter", "-I", "OUTPUT", "1", "-p", "udp", "-j", QUIC_CHAIN],
        );
        cmds
    }

    /// Apply NAT REDIRECT rules (and optional QUIC UDP/443 DROP rules) for both IPv4 and IPv6.
    /// Returns `Ok(true)` if iptables rules were applied, `Ok(false)` if management is disabled.
    pub fn apply(&self, cfg: &CaptureConfig) -> Result<bool> {
        if !self.enabled {
            return Ok(false);
        }

        // Always start from a clean slate so rules never duplicate.
        let _ = self.cleanup();

        let own_uid = current_euid();
        let nat_cmds = self.build_nat_commands(cfg, own_uid);
        for cmd in &nat_cmds {
            let refs: Vec<&str> = cmd.iter().map(String::as_str).collect();
            run_table_cmd("iptables", &refs)?;
        }

        // Apply IPv6 NAT REDIRECT (non-fatal on kernels without ip6table_nat)
        let mut ipv6_nat_applied = true;
        let nat6_cmds = self.build_nat6_commands(cfg, own_uid);
        for cmd in &nat6_cmds {
            let refs: Vec<&str> = cmd.iter().map(String::as_str).collect();
            if let Err(err) = run_table_cmd("ip6tables", &refs) {
                tracing::warn!("Failed to apply IPv6 NAT rule (non-fatal): {err}");
                cleanup_table("ip6tables");
                ipv6_nat_applied = false;
                break;
            }
        }

        // 2. Optionally block QUIC (UDP/443) so apps fall back to HTTPS over TCP
        if cfg.block_quic {
            if let Err(err) = self.apply_quic_block("iptables", cfg, own_uid, false) {
                tracing::warn!("Failed to apply IPv4 SKYNET_QUIC rules (non-fatal): {err}");
            }
            if let Err(err) = self.apply_quic_block("ip6tables", cfg, own_uid, true) {
                tracing::warn!("Failed to apply IPv6 SKYNET_QUIC rules (non-fatal): {err}");
            }
        }

        tracing::info!(
            "Applied iptables rules: mode={}, port_mode={}, custom_ports={:?}, uids={:?}, block_quic={}, ipv6_nat={}, proxy_port={}",
            cfg.mode.as_str(),
            cfg.port_mode.as_str(),
            cfg.custom_ports,
            cfg.target_uids,
            cfg.block_quic,
            ipv6_nat_applied,
            self.proxy_port
        );
        Ok(true)
    }

    fn apply_quic_block(
        &self,
        bin: &str,
        cfg: &CaptureConfig,
        own_uid: u32,
        ipv6: bool,
    ) -> Result<()> {
        let cmds = self.build_quic_commands_for_family(cfg, own_uid, ipv6);
        for cmd in &cmds {
            let refs: Vec<&str> = cmd.iter().map(String::as_str).collect();
            run_table_cmd(bin, &refs)?;
        }
        Ok(())
    }

    /// Idempotently remove all SkyNet iptables & ip6tables jumps, flush chains, and delete chains.
    pub fn cleanup(&self) -> Result<bool> {
        if !self.enabled {
            return Ok(false);
        }

        cleanup_table("iptables");
        cleanup_table("ip6tables");

        tracing::info!("Cleaned up SkyNet iptables & ip6tables rules");
        Ok(true)
    }
}

fn cleanup_table(bin: &str) {
    // Remove any jump rules from nat OUTPUT -> SKYNET_OUTPUT
    for _ in 0..8 {
        if run_table_cmd_quiet(bin, &["-t", "nat", "-D", "OUTPUT", "-p", "tcp", "-j", NAT_CHAIN])
            .is_err()
        {
            break;
        }
    }
    let _ = run_table_cmd_quiet(bin, &["-t", "nat", "-F", NAT_CHAIN]);
    let _ = run_table_cmd_quiet(bin, &["-t", "nat", "-X", NAT_CHAIN]);

    // Remove any jump rules from filter OUTPUT -> SKYNET_QUIC
    for _ in 0..8 {
        if run_table_cmd_quiet(
            bin,
            &["-t", "filter", "-D", "OUTPUT", "-p", "udp", "-j", QUIC_CHAIN],
        )
        .is_err()
        {
            break;
        }
    }
    let _ = run_table_cmd_quiet(bin, &["-t", "filter", "-F", QUIC_CHAIN]);
    let _ = run_table_cmd_quiet(bin, &["-t", "filter", "-X", QUIC_CHAIN]);
}

impl Drop for IptablesManager {
    fn drop(&mut self) {
        if self.enabled {
            let _ = self.cleanup();
        }
    }
}

fn run_table_cmd(bin: &str, args: &[&str]) -> Result<()> {
    let output = Command::new(bin)
        .arg("-w")
        .args(args)
        .output()
        .map_err(|e| anyhow::anyhow!("failed to spawn {bin} {:?}: {e}", args))?;

    if !output.status.success() {
        let stderr = String::from_utf8_lossy(&output.stderr);
        anyhow::bail!("{bin} {:?} failed: {}", args, stderr.trim());
    }
    Ok(())
}

fn run_table_cmd_quiet(bin: &str, args: &[&str]) -> Result<()> {
    let output = Command::new(bin).arg("-w").args(args).output()?;
    if output.status.success() {
        Ok(())
    } else {
        anyhow::bail!("{bin} returned non-zero")
    }
}

#[cfg(unix)]
fn current_euid() -> u32 {
    unsafe { libc::geteuid() }
}

#[cfg(not(unix))]
fn current_euid() -> u32 {
    0
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_iptables_standard_custom_and_all_port_modes() {
        let mgr = IptablesManager::new(false, 18080, 18081);

        // 1. Standard mode (whitelist) -> ports 80 and 443
        let cfg_std = CaptureConfig {
            capturing: true,
            mode: CaptureMode::Whitelist,
            target_uids: vec![10234],
            bypass_hosts: vec![],
            block_quic: true,
            port_mode: PortMode::Standard,
            custom_ports: vec![80, 443, 8080, 8443],
            ..Default::default()
        };
        let cmds_std = mgr.build_nat_commands(&cfg_std, 0);
        let joined_std: Vec<String> = cmds_std.iter().map(|c| c.join(" ")).collect();
        assert!(joined_std.iter().any(|s| s.contains("-d 127.0.0.0/8 -j RETURN")));
        assert!(joined_std.iter().any(|s| s.contains("--uid-owner 0 -j RETURN")));
        assert!(joined_std.iter().any(|s| s.contains("--dport 18080 -j RETURN")));
        assert!(joined_std.iter().any(|s| s.contains("--dport 18081 -j RETURN")));
        assert!(joined_std.iter().any(|s| s.contains("--dport 80 -m owner --uid-owner 10234 -j REDIRECT --to-ports 18080")));
        assert!(joined_std.iter().any(|s| s.contains("--dport 443 -m owner --uid-owner 10234 -j REDIRECT --to-ports 18080")));
        assert!(!joined_std.iter().any(|s| s.contains("--dport 8080")));

        // 2. Custom mode (whitelist) -> skips 0, duplicates, proxy_port, api_port
        let cfg_custom = CaptureConfig {
            capturing: true,
            mode: CaptureMode::Whitelist,
            target_uids: vec![10234],
            bypass_hosts: vec![],
            block_quic: true,
            port_mode: PortMode::Custom,
            custom_ports: vec![0, 8080, 8443, 8080, 18080, 18081, 9090],
            ..Default::default()
        };
        let cmds_custom = mgr.build_nat_commands(&cfg_custom, 0);
        let redirect_custom: Vec<String> = cmds_custom
            .iter()
            .map(|c| c.join(" "))
            .filter(|s| s.contains("REDIRECT"))
            .collect();
        assert_eq!(redirect_custom.len(), 3);
        assert!(redirect_custom[0].contains("--dport 8080"));
        assert!(redirect_custom[1].contains("--dport 8443"));
        assert!(redirect_custom[2].contains("--dport 9090"));

        // 3. All TCP ports mode -> no --dport on REDIRECT, safety RETURNs still present
        let cfg_all = CaptureConfig {
            capturing: true,
            mode: CaptureMode::All,
            target_uids: vec![],
            bypass_hosts: vec![],
            block_quic: true,
            port_mode: PortMode::All,
            custom_ports: vec![],
            ..Default::default()
        };
        let cmds_all = mgr.build_nat_commands(&cfg_all, 0);
        let joined_all: Vec<String> = cmds_all.iter().map(|c| c.join(" ")).collect();
        assert!(joined_all.iter().any(|s| s.contains("-d 127.0.0.0/8 -j RETURN")));
        assert!(joined_all.iter().any(|s| s.contains("--uid-owner 0 -j RETURN")));
        assert!(joined_all.iter().any(|s| s.contains("--dport 18080 -j RETURN")));
        assert!(joined_all.iter().any(|s| s.contains("--dport 18081 -j RETURN")));
        let redirects_all: Vec<&String> = joined_all.iter().filter(|s| s.contains("REDIRECT")).collect();
        assert_eq!(redirects_all.len(), 1);
        assert_eq!(
            redirects_all[0],
            "-t nat -A SKYNET_OUTPUT -p tcp -j REDIRECT --to-ports 18080"
        );
    }

    #[test]
    fn test_ip6tables_nat_and_quic_commands() {
        let mgr = IptablesManager::new(false, 18080, 18081);
        let cfg = CaptureConfig {
            capturing: true,
            mode: CaptureMode::Whitelist,
            target_uids: vec![10234],
            bypass_hosts: vec![],
            block_quic: true,
            port_mode: PortMode::Standard,
            custom_ports: vec![],
            ..Default::default()
        };

        let nat6: Vec<String> = mgr
            .build_nat6_commands(&cfg, 0)
            .iter()
            .map(|c| c.join(" "))
            .collect();
        assert!(nat6.iter().any(|s| s.contains("-d ::1/128 -j RETURN")));
        assert!(!nat6.iter().any(|s| s.contains("127.0.0.0/8")));
        assert!(nat6.iter().any(|s| s.contains("--dport 443 -m owner --uid-owner 10234 -j REDIRECT --to-ports 18080")));

        let quic6: Vec<String> = mgr
            .build_quic_commands_for_family(&cfg, 0, true)
            .iter()
            .map(|c| c.join(" "))
            .collect();
        assert!(quic6.iter().any(|s| s.contains("-d ::1/128 -j RETURN")));
        assert!(quic6.iter().any(|s| s.contains("-p udp --dport 443 -m owner --uid-owner 10234 -j DROP")));
    }
}
