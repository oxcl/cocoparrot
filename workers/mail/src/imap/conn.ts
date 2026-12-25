// Line/literal-oriented TCP(+TLS) connection used by both the IMAP and SMTP clients (Workers: cloudflare:sockets).
import { connect } from "cloudflare:sockets";

export type Security = "tls" | "starttls" | "none";
export type Seg = string | Uint8Array;

const td = new TextDecoder(), te = new TextEncoder();
const IO_TIMEOUT = 25_000;

export class Conn {
  private socket: Socket;
  private reader!: ReadableStreamDefaultReader<Uint8Array>;
  private writer!: WritableStreamDefaultWriter<Uint8Array>;
  private buf = new Uint8Array(0);

  constructor(private host: string, private port: number, private security: Security) {
    this.socket = connect({ hostname: host, port }, { secureTransport: security === "tls" ? "on" : security === "starttls" ? "starttls" : "off", allowHalfOpen: false });
    this.bind();
  }
  private bind() { this.reader = this.socket.readable.getReader(); this.writer = this.socket.writable.getWriter(); this.buf = new Uint8Array(0); }

  /** Upgrade a plain connection to TLS (after the server accepted STARTTLS). */
  async startTls() {
    this.reader.releaseLock(); this.writer.releaseLock();
    this.socket = this.socket.startTls({ expectedServerHostname: this.host });
    this.bind();
  }

  private async fill() {
    const r = await Promise.race([this.reader.read(), new Promise<never>((_, no) => setTimeout(() => no(new Error(`timeout reading from ${this.host}`)), IO_TIMEOUT))]);
    if (r.done) throw new Error(`connection to ${this.host} closed`);
    const n = new Uint8Array(this.buf.length + r.value.length); n.set(this.buf); n.set(r.value, this.buf.length); this.buf = n;
  }
  async readLine(): Promise<string> {
    for (;;) {
      for (let i = 0; i < this.buf.length - 1; i++) if (this.buf[i] === 13 && this.buf[i + 1] === 10) {
        const line = td.decode(this.buf.subarray(0, i)); this.buf = this.buf.subarray(i + 2); return line;
      }
      await this.fill();
    }
  }
  async readBytes(n: number): Promise<Uint8Array> {
    while (this.buf.length < n) await this.fill();
    const out = this.buf.slice(0, n); this.buf = this.buf.subarray(n); return out;
  }
  async write(s: string | Uint8Array) { await this.writer.write(typeof s === "string" ? te.encode(s) : s); }
  async close() { try { await this.writer.close(); } catch { /* already closed */ } try { await this.socket.close(); } catch { /* ditto */ } }
}
