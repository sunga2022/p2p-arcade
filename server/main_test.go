package main

import (
	"bufio"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"net"
	"strings"
	"testing"
	"time"
)

func sendProbe(t *testing.T, udpConn *net.UDPConn, srvUDP *net.UDPAddr, token string) {
	t.Helper()
	pkt := make([]byte, 3+len(token))
	pkt[0] = Magic0
	pkt[1] = Magic1
	pkt[2] = PktProbe
	copy(pkt[3:], []byte(token))
	if _, err := udpConn.WriteToUDP(pkt, srvUDP); err != nil {
		t.Fatalf("write probe: %v", err)
	}
	buf := make([]byte, 256)
	_ = udpConn.SetReadDeadline(time.Now().Add(2 * time.Second))
	n, _, err := udpConn.ReadFromUDP(buf)
	if err != nil {
		t.Fatalf("read probe ack: %v", err)
	}
	if n < 3 || buf[0] != Magic0 || buf[1] != Magic1 || buf[2] != PktProbeAck {
		t.Fatalf("unexpected probe ack: %x", buf[:n])
	}
}

func TestConnectionCodeP2PAndRelay(t *testing.T) {
	srv, err := StartSignalingServer("127.0.0.1:0", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("start server: %v", err)
	}
	defer srv.Close()

	srvUDPAddr, _ := net.ResolveUDPAddr("udp", fmt.Sprintf("127.0.0.1:%d", srv.UDPPort()))

	// Connect Host & Guest over TCP
	hostTCP, err := net.Dial("tcp", srv.TCPAddr())
	if err != nil {
		t.Fatalf("host dial: %v", err)
	}
	defer hostTCP.Close()
	guestTCP, err := net.Dial("tcp", srv.TCPAddr())
	if err != nil {
		t.Fatalf("guest dial: %v", err)
	}
	defer guestTCP.Close()

	hostScanner := bufio.NewScanner(hostTCP)
	guestScanner := bufio.NewScanner(guestTCP)

	_ = json.NewEncoder(hostTCP).Encode(IncomingMessage{Type: "hello", ClientName: "HostP1", RomHash: "kof97"})
	_ = json.NewEncoder(guestTCP).Encode(IncomingMessage{Type: "hello", ClientName: "GuestP2", RomHash: "kof97"})

	if !hostScanner.Scan() || !guestScanner.Scan() {
		t.Fatalf("expected welcome messages")
	}
	var hostWelcome, guestWelcome WelcomeMessage
	if err := json.Unmarshal(hostScanner.Bytes(), &hostWelcome); err != nil {
		t.Fatalf("unmarshal host welcome: %v", err)
	}
	if err := json.Unmarshal(guestScanner.Bytes(), &guestWelcome); err != nil {
		t.Fatalf("unmarshal guest welcome: %v", err)
	}

	if len(hostWelcome.Code) != 7 || hostWelcome.Code[3] != '-' {
		t.Fatalf("invalid host code format: %q", hostWelcome.Code)
	}
	if hostWelcome.Code == guestWelcome.Code {
		t.Fatalf("expected distinct codes")
	}

	// Open UDP sockets and probe server
	hostUDP, _ := net.ListenUDP("udp", &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: 0})
	defer hostUDP.Close()
	guestUDP, _ := net.ListenUDP("udp", &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: 0})
	defer guestUDP.Close()

	sendProbe(t, hostUDP, srvUDPAddr, hostWelcome.Token)
	sendProbe(t, guestUDP, srvUDPAddr, guestWelcome.Token)

	// Guest connects using Host's code (lowercase & without dash to test normalization)
	rawInput := strings.ToLower(strings.ReplaceAll(hostWelcome.Code, "-", ""))
	_ = json.NewEncoder(guestTCP).Encode(IncomingMessage{Type: "connect", TargetCode: rawInput})

	if !hostScanner.Scan() || !guestScanner.Scan() {
		t.Fatalf("expected match_ready on both peers")
	}
	var hostMatch, guestMatch MatchReadyMessage
	_ = json.Unmarshal(hostScanner.Bytes(), &hostMatch)
	_ = json.Unmarshal(guestScanner.Bytes(), &guestMatch)

	if hostMatch.Type != "match_ready" || guestMatch.Type != "match_ready" {
		t.Fatalf("expected match_ready, got host=%s guest=%s", hostMatch.Type, guestMatch.Type)
	}
	if hostMatch.SessionID != guestMatch.SessionID || hostMatch.Role != 1 || guestMatch.Role != 2 {
		t.Fatalf("mismatch session/roles: host=%+v guest=%+v", hostMatch, guestMatch)
	}

	// 1) Test Direct P2P UDP packet from Guest -> Host
	peerHostAddr, err := net.ResolveUDPAddr("udp", guestMatch.PeerUDP)
	if err != nil {
		t.Fatalf("resolve peer udp: %v", err)
	}
	directMsg := []byte("P2\x05DIRECT_INPUT")
	_, _ = guestUDP.WriteToUDP(directMsg, peerHostAddr)

	buf := make([]byte, 256)
	_ = hostUDP.SetReadDeadline(time.Now().Add(2 * time.Second))
	n, _, err := hostUDP.ReadFromUDP(buf)
	if err != nil || string(buf[:n]) != string(directMsg) {
		t.Fatalf("direct p2p receive failed: err=%v got=%q", err, string(buf[:n]))
	}

	// 2) Test Relay Fallback from Guest -> Server -> Host
	inner := []byte("P2\x05RELAY_INPUT")
	relayPkt := make([]byte, 3+4+1+len(inner))
	relayPkt[0] = Magic0
	relayPkt[1] = Magic1
	relayPkt[2] = PktRelayWrap
	binary.BigEndian.PutUint32(relayPkt[3:7], guestMatch.SessionID)
	relayPkt[7] = guestMatch.Role
	copy(relayPkt[8:], inner)
	_, _ = guestUDP.WriteToUDP(relayPkt, srvUDPAddr)

	_ = hostUDP.SetReadDeadline(time.Now().Add(2 * time.Second))
	n, _, err = hostUDP.ReadFromUDP(buf)
	if err != nil || string(buf[:n]) != string(inner) {
		t.Fatalf("relay receive failed: err=%v got=%q", err, string(buf[:n]))
	}
}
