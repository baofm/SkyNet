use std::net::SocketAddr;

/// Look up the owning Linux/Android UID of a local client socket by matching its ephemeral port
/// in `/proc/net/tcp` and `/proc/net/tcp6`. Returns `None` on non-Linux/Android platforms or if not found.
#[cfg(any(target_os = "linux", target_os = "android"))]
pub fn lookup_uid_by_peer(peer_addr: SocketAddr) -> Option<u32> {
    let port = peer_addr.port();
    match peer_addr {
        SocketAddr::V4(_) => parse_proc_net_file("/proc/net/tcp", port)
            .or_else(|| parse_proc_net_file("/proc/net/tcp6", port)),
        SocketAddr::V6(_) => parse_proc_net_file("/proc/net/tcp6", port)
            .or_else(|| parse_proc_net_file("/proc/net/tcp", port)),
    }
}

#[cfg(not(any(target_os = "linux", target_os = "android")))]
pub fn lookup_uid_by_peer(_peer_addr: SocketAddr) -> Option<u32> {
    None
}

#[cfg(any(target_os = "linux", target_os = "android"))]
fn parse_proc_net_file(path: &str, target_port: u16) -> Option<u32> {
    let content = std::fs::read_to_string(path).ok()?;
    parse_proc_net_content(&content, target_port)
}

#[cfg(any(target_os = "linux", target_os = "android", test))]
fn parse_proc_net_content(content: &str, target_port: u16) -> Option<u32> {
    for line in content.lines().skip(1) {
        let mut cols = line.split_whitespace();
        let _sl = cols.next()?;
        let local_addr = cols.next()?;
        let _rem_addr = cols.next()?;
        let state = cols.next()?;
        // Skip LISTEN sockets (0A)
        if state == "0A" {
            continue;
        }
        let (_, port_hex) = local_addr.split_once(':')?;
        let port = u16::from_str_radix(port_hex, 16).ok()?;
        if port != target_port {
            continue;
        }
        // Skip tx/rx, tr/tm, retrnsmt -> next is uid (index 7)
        let _tx_rx = cols.next()?;
        let _tr_tm = cols.next()?;
        let _retrnsmt = cols.next()?;
        let uid_str = cols.next()?;
        if let Ok(uid) = uid_str.parse::<u32>() {
            return Some(uid);
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_parse_proc_net_content() {
        let sample = "\
  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode
   0: 0100007F:46A0 00000000:0000 0A 00000000:00000000 00:00000000 00000000     0        0 12345
   1: 0A00020F:C350 5DB8D822:01BB 01 00000000:00000000 00:00000000 00000000 10234        0 67890
";
        // 0xC350 = 50000
        assert_eq!(parse_proc_net_content(sample, 50000), Some(10234));
        // 0x46A0 = 18080 (LISTEN, skipped)
        assert_eq!(parse_proc_net_content(sample, 18080), None);
    }
}
