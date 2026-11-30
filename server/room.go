package main

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net"
	"strings"
	"sync"
	"sync/atomic"
)

// Unambiguous alphabet for human-readable 6-char connection codes (e.g. K8M-492).
const codeAlphabet = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"

type Peer struct {
	Code       string
	Token      string
	ClientName string
	RomHash    string

	TCPConn    net.Conn
	TCPEncoder *json.Encoder
	tcpMu      sync.Mutex

	UDPAddr   *net.UDPAddr
	SessionID uint32
	Role      uint8 // 1 = Host (code owner), 2 = Guest (joiner)
}

func (p *Peer) SendJSON(v any) error {
	p.tcpMu.Lock()
	defer p.tcpMu.Unlock()
	if p.TCPConn == nil {
		return fmt.Errorf("tcp conn closed")
	}
	return p.TCPEncoder.Encode(v)
}

type Session struct {
	ID    uint32
	Host  *Peer
	Guest *Peer
}

type Registry struct {
	mu            sync.RWMutex
	peersByCode   map[string]*Peer
	peersByToken  map[string]*Peer
	sessionsByID  map[uint32]*Session
	nextSessionID atomic.Uint32
}

func NewRegistry() *Registry {
	r := &Registry{
		peersByCode:  make(map[string]*Peer),
		peersByToken: make(map[string]*Peer),
		sessionsByID: make(map[uint32]*Session),
	}
	r.nextSessionID.Store(1000)
	return r
}

func generateCode() string {
	b := make([]byte, 6)
	_, _ = rand.Read(b)
	out := make([]byte, 7)
	for i := 0; i < 6; i++ {
		ch := codeAlphabet[int(b[i])%len(codeAlphabet)]
		if i < 3 {
			out[i] = ch
		} else {
			out[i+1] = ch
		}
	}
	out[3] = '-'
	return string(out)
}

func generateToken() string {
	b := make([]byte, 4) // 4 bytes -> 8 hex chars
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

func NormalizeCode(raw string) string {
	cleaned := strings.ToUpper(strings.TrimSpace(raw))
	cleaned = strings.ReplaceAll(cleaned, " ", "")
	cleaned = strings.ReplaceAll(cleaned, "-", "")
	if len(cleaned) == 6 {
		return cleaned[:3] + "-" + cleaned[3:]
	}
	return cleaned
}

func (r *Registry) RegisterPeer(conn net.Conn, name, romHash string) *Peer {
	r.mu.Lock()
	defer r.mu.Unlock()

	var code string
	for {
		code = generateCode()
		if _, exists := r.peersByCode[code]; !exists {
			break
		}
	}
	token := generateToken()
	p := &Peer{
		Code:       code,
		Token:      token,
		ClientName: name,
		RomHash:    romHash,
		TCPConn:    conn,
		TCPEncoder: json.NewEncoder(conn),
	}
	r.peersByCode[code] = p
	r.peersByToken[token] = p
	return p
}

func (r *Registry) UpdateUDPAddr(token string, addr *net.UDPAddr) (*Peer, bool) {
	r.mu.Lock()
	defer r.mu.Unlock()
	p, ok := r.peersByToken[token]
	if !ok {
		return nil, false
	}
	addrCopy := *addr
	p.UDPAddr = &addrCopy
	return p, true
}

func (r *Registry) ConnectByCode(guest *Peer, targetCode string) (*Session, error) {
	norm := NormalizeCode(targetCode)
	r.mu.Lock()
	defer r.mu.Unlock()

	host, ok := r.peersByCode[norm]
	if !ok {
		return nil, fmt.Errorf("未找到连接码 %s，请确认好友已在线", norm)
	}
	if host == guest {
		return nil, fmt.Errorf("不能连接自己的连接码")
	}
	if host.SessionID != 0 {
		return nil, fmt.Errorf("好友 %s 当前正在对战中", norm)
	}
	if guest.SessionID != 0 {
		return nil, fmt.Errorf("你当前已在对战会话中")
	}

	sid := r.nextSessionID.Add(1)
	host.SessionID = sid
	host.Role = 1
	guest.SessionID = sid
	guest.Role = 2

	sess := &Session{
		ID:    sid,
		Host:  host,
		Guest: guest,
	}
	r.sessionsByID[sid] = sess
	return sess, nil
}

func (r *Registry) GetSession(id uint32) (*Session, bool) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	s, ok := r.sessionsByID[id]
	return s, ok
}

func (r *Registry) LeaveSession(p *Peer) *Peer {
	r.mu.Lock()
	defer r.mu.Unlock()
	if p.SessionID == 0 {
		return nil
	}
	sess, ok := r.sessionsByID[p.SessionID]
	delete(r.sessionsByID, p.SessionID)
	p.SessionID = 0
	p.Role = 0
	if !ok {
		return nil
	}
	var other *Peer
	if sess.Host == p {
		other = sess.Guest
	} else {
		other = sess.Host
	}
	if other != nil {
		other.SessionID = 0
		other.Role = 0
	}
	return other
}

func (r *Registry) UnregisterPeer(p *Peer) *Peer {
	other := r.LeaveSession(p)
	r.mu.Lock()
	defer r.mu.Unlock()
	delete(r.peersByCode, p.Code)
	delete(r.peersByToken, p.Token)
	return other
}
