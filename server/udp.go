package main

import (
	"encoding/binary"
	"log"
	"net"
)

const (
	Magic0 byte = 0x50 // 'P'
	Magic1 byte = 0x32 // '2'

	PktProbe     byte = 0x01 // [2B magic][1B type][8B ascii token]
	PktProbeAck  byte = 0x02 // [2B magic][1B type][public addr string]
	PktRelayWrap byte = 0x10 // [2B magic][1B type][4B session_id][1B sender_role][inner payload]
)

type UDPServer struct {
	conn       *net.UDPConn
	registry   *Registry
	allowRelay bool
}

func StartUDPServer(addr string, registry *Registry, allowRelay bool) (*UDPServer, error) {
	udpAddr, err := net.ResolveUDPAddr("udp", addr)
	if err != nil {
		return nil, err
	}
	conn, err := net.ListenUDP("udp", udpAddr)
	if err != nil {
		return nil, err
	}
	s := &UDPServer{
		conn:       conn,
		registry:   registry,
		allowRelay: allowRelay,
	}
	go s.serveLoop()
	return s, nil
}

func (s *UDPServer) Port() int {
	return s.conn.LocalAddr().(*net.UDPAddr).Port
}

func (s *UDPServer) Close() error {
	return s.conn.Close()
}

func (s *UDPServer) serveLoop() {
	buf := make([]byte, 2048)
	for {
		n, remote, err := s.conn.ReadFromUDP(buf)
		if err != nil {
			return
		}
		if n < 3 || buf[0] != Magic0 || buf[1] != Magic1 {
			continue
		}
		pktType := buf[2]
		switch pktType {
		case PktProbe:
			s.handleProbe(buf[3:n], remote)
		case PktRelayWrap:
			if s.allowRelay {
				s.handleRelay(buf[3:n], remote)
			}
		}
	}
}

func (s *UDPServer) handleProbe(payload []byte, remote *net.UDPAddr) {
	if len(payload) < 8 {
		return
	}
	token := string(payload[:8])
	peer, ok := s.registry.UpdateUDPAddr(token, remote)
	if !ok {
		return
	}
	log.Printf("[UDP] Probe from %s -> public UDP %s", peer.Code, remote.String())

	addrBytes := []byte(remote.String())
	ack := make([]byte, 3+len(addrBytes))
	ack[0] = Magic0
	ack[1] = Magic1
	ack[2] = PktProbeAck
	copy(ack[3:], addrBytes)
	_, _ = s.conn.WriteToUDP(ack, remote)
}

func (s *UDPServer) handleRelay(payload []byte, remote *net.UDPAddr) {
	// [4B session_id][1B sender_role][inner packet...]
	if len(payload) < 6 {
		return
	}
	sessionID := binary.BigEndian.Uint32(payload[0:4])
	senderRole := payload[4]
	inner := payload[5:]

	sess, ok := s.registry.GetSession(sessionID)
	if !ok {
		return
	}

	var target *Peer
	if senderRole == 1 {
		target = sess.Guest
		if sess.Host != nil {
			addrCopy := *remote
			sess.Host.UDPAddr = &addrCopy
		}
	} else if senderRole == 2 {
		target = sess.Host
		if sess.Guest != nil {
			addrCopy := *remote
			sess.Guest.UDPAddr = &addrCopy
		}
	}

	if target != nil && target.UDPAddr != nil {
		_, _ = s.conn.WriteToUDP(inner, target.UDPAddr)
	}
}
