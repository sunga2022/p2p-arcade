package main

import (
	"bufio"
	"encoding/json"
	"flag"
	"log"
	"net"
)

type IncomingMessage struct {
	Type       string `json:"type"`
	ClientName string `json:"client_name,omitempty"`
	RomHash    string `json:"rom_hash,omitempty"`
	TargetCode string `json:"target_code,omitempty"`
}

type WelcomeMessage struct {
	Type    string `json:"type"`
	Code    string `json:"code"`
	Token   string `json:"token"`
	UDPPort int    `json:"udp_port"`
}

type MatchReadyMessage struct {
	Type         string `json:"type"`
	SessionID    uint32 `json:"session_id"`
	Role         uint8  `json:"role"` // 1=Host, 2=Guest
	PeerCode     string `json:"peer_code"`
	PeerName     string `json:"peer_name"`
	PeerUDP      string `json:"peer_udp"`
	RelayUDPPort int    `json:"relay_udp_port"`
	RomHash      string `json:"rom_hash"`
}

type ErrorMessage struct {
	Type    string `json:"type"`
	Message string `json:"message"`
}

type PeerLeftMessage struct {
	Type   string `json:"type"`
	Reason string `json:"reason"`
}

type SignalingServer struct {
	tcpListener net.Listener
	udpServer   *UDPServer
	registry    *Registry
}

func StartSignalingServer(tcpAddr, udpAddr string) (*SignalingServer, error) {
	return StartSignalingServerWithOptions(tcpAddr, udpAddr, true)
}

func StartSignalingServerWithOptions(tcpAddr, udpAddr string, allowRelay bool) (*SignalingServer, error) {
	reg := NewRegistry()
	udpSrv, err := StartUDPServer(udpAddr, reg, allowRelay)
	if err != nil {
		return nil, err
	}
	ln, err := net.Listen("tcp", tcpAddr)
	if err != nil {
		_ = udpSrv.Close()
		return nil, err
	}
	s := &SignalingServer{
		tcpListener: ln,
		udpServer:   udpSrv,
		registry:    reg,
	}
	go s.acceptLoop()
	return s, nil
}

func (s *SignalingServer) TCPAddr() string {
	return s.tcpListener.Addr().String()
}

func (s *SignalingServer) UDPPort() int {
	return s.udpServer.Port()
}

func (s *SignalingServer) Close() {
	_ = s.tcpListener.Close()
	_ = s.udpServer.Close()
}

func (s *SignalingServer) acceptLoop() {
	for {
		conn, err := s.tcpListener.Accept()
		if err != nil {
			return
		}
		go s.handleConn(conn)
	}
}

func (s *SignalingServer) handleConn(conn net.Conn) {
	defer conn.Close()
	scanner := bufio.NewScanner(conn)
	var peer *Peer

	defer func() {
		if peer != nil {
			log.Printf("[TCP] Peer %s disconnected", peer.Code)
			if other := s.registry.UnregisterPeer(peer); other != nil {
				_ = other.SendJSON(PeerLeftMessage{
					Type:   "peer_left",
					Reason: "好友已断开连接",
				})
			}
		}
	}()

	for scanner.Scan() {
		line := scanner.Bytes()
		if len(line) == 0 {
			continue
		}
		var msg IncomingMessage
		if err := json.Unmarshal(line, &msg); err != nil {
			continue
		}

		switch msg.Type {
		case "hello":
			if peer != nil {
				continue
			}
			name := msg.ClientName
			if name == "" {
				name = "ArcadePlayer"
			}
			romHash := msg.RomHash
			if romHash == "" {
				romHash = "prototype-v1"
			}
			peer = s.registry.RegisterPeer(conn, name, romHash)
			log.Printf("[TCP] Registered %s (%s) from %s", peer.Code, peer.ClientName, conn.RemoteAddr())
			_ = peer.SendJSON(WelcomeMessage{
				Type:    "welcome",
				Code:    peer.Code,
				Token:   peer.Token,
				UDPPort: s.udpServer.Port(),
			})

		case "connect":
			if peer == nil {
				continue
			}
			if msg.RomHash != "" {
				peer.RomHash = msg.RomHash
			}
			sess, err := s.registry.ConnectByCode(peer, msg.TargetCode)
			if err != nil {
				_ = peer.SendJSON(ErrorMessage{
					Type:    "error",
					Message: err.Error(),
				})
				continue
			}
			hostUDP := ""
			if sess.Host.UDPAddr != nil {
				hostUDP = sess.Host.UDPAddr.String()
			}
			guestUDP := ""
			if sess.Guest.UDPAddr != nil {
				guestUDP = sess.Guest.UDPAddr.String()
			}

			log.Printf("[MATCH] Session %d: Host %s (%s) <-> Guest %s (%s)",
				sess.ID, sess.Host.Code, hostUDP, sess.Guest.Code, guestUDP)

			_ = sess.Host.SendJSON(MatchReadyMessage{
				Type:         "match_ready",
				SessionID:    sess.ID,
				Role:         1,
				PeerCode:     sess.Guest.Code,
				PeerName:     sess.Guest.ClientName,
				PeerUDP:      guestUDP,
				RelayUDPPort: s.udpServer.Port(),
				RomHash:      sess.Host.RomHash,
			})
			_ = sess.Guest.SendJSON(MatchReadyMessage{
				Type:         "match_ready",
				SessionID:    sess.ID,
				Role:         2,
				PeerCode:     sess.Host.Code,
				PeerName:     sess.Host.ClientName,
				PeerUDP:      hostUDP,
				RelayUDPPort: s.udpServer.Port(),
				RomHash:      sess.Host.RomHash,
			})

		case "leave":
			if peer == nil {
				continue
			}
			if other := s.registry.LeaveSession(peer); other != nil {
				_ = other.SendJSON(PeerLeftMessage{
					Type:   "peer_left",
					Reason: "好友已退出房间",
				})
			}

		case "ping":
			if peer != nil {
				_ = peer.SendJSON(map[string]string{"type": "pong"})
			}
		}
	}
}

func main() {
	tcpAddr := flag.String("tcp", ":7788", "TCP signaling listen address")
	udpAddr := flag.String("udp", ":7789", "UDP NAT probe listen address")
	allowRelay := flag.Bool("relay", false, "Allow UDP relay fallback (default false = pure P2P mode)")
	flag.Parse()

	srv, err := StartSignalingServerWithOptions(*tcpAddr, *udpAddr, *allowRelay)
	if err != nil {
		log.Fatalf("Failed to start server: %v", err)
	}
	mode := "Pure P2P (Signaling Only)"
	if *allowRelay {
		mode = "P2P + Relay Fallback"
	}
	log.Printf("P2P Arcade Server [%s] listening on TCP %s and UDP :%d", mode, srv.TCPAddr(), srv.UDPPort())
	select {}
}
