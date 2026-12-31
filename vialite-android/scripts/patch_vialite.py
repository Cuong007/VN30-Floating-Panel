#!/usr/bin/env python3
"""Patch the pinned Vialite checkout with an Android USB Host transport."""
from pathlib import Path
import sys

root = Path(sys.argv[1] if len(sys.argv) > 1 else ".")
transport = root / "src/protocol/transport.ts"
hook = root / "src/hooks/useConnectionTransition.ts"
s = transport.read_text(encoding="utf-8")
needle = 'import { MSG_LEN, VIAL_USAGE, VIAL_USAGE_PAGE } from "./constants.ts";'
if "interface AndroidVialBridge" not in s:
    if needle not in s:
        raise SystemExit("transport import anchor not found; upstream changed")
    s = s.replace(needle, needle + """

declare global {
  interface Window {
    AndroidVial?: {
      connect(): string;
      transact(packetBase64: string, timeoutMs: number): string;
      close(): string;
    };
  }
}
""", 1)
old = 'static async requestDevice(): Promise<HidTransport> {\n    if (!("hid" in navigator)) {'
new = 'static async requestDevice(): Promise<Transport> {\n    if (window.AndroidVial) return AndroidUsbTransport.requestDevice();\n    if (!("hid" in navigator)) {'
if "static async requestDevice(): Promise<Transport>" not in s:
    if old not in s:
        raise SystemExit("requestDevice anchor not found; upstream changed")
    s = s.replace(old, new, 1)
if "class AndroidUsbTransport implements Transport" not in s:
    anchor = "function sleep(ms: number): Promise<void> {"
    if anchor not in s:
        raise SystemExit("transport insertion anchor not found; upstream changed")
    adapter = r'''
/** Android WebView transport. USB permission and interrupt I/O live in the native bridge. */
class AndroidUsbTransport implements Transport {
  readonly productName: string;
  readonly vendorId: number;
  readonly productId: number;
  onDisconnect: (() => void) | null = null;
  onFatal: ((err: ProtocolError) => void) | null = null;
  private disconnected = false;

  private constructor(info: { productName: string; vendorId: number; productId: number }) {
    this.productName = info.productName;
    this.vendorId = info.vendorId;
    this.productId = info.productId;
    window.addEventListener("vial-android-disconnect", this.handleDisconnect);
  }

  static async requestDevice(): Promise<AndroidUsbTransport> {
    const bridge = window.AndroidVial;
    if (!bridge) throw new ProtocolError("Android USB bridge unavailable", "webhidUnsupported");
    let result: any;
    try {
      result = JSON.parse(bridge.connect());
    } catch (err) {
      throw new ProtocolError("Android USB connection failed: " + String(err), "commFailed");
    }
    if (!result?.ok) {
      throw new ProtocolError(result?.error || "Android USB connection failed", "noDeviceSelected");
    }
    return new AndroidUsbTransport(result.device);
  }

  async send(cmd: Uint8Array<ArrayBuffer>, retries = 5, timeoutMs = 500): Promise<Uint8Array<ArrayBuffer>> {
    if (cmd.length > MSG_LEN) throw new ProtocolError("message must be less than 32 bytes");
    if (this.disconnected) throw new ProtocolError("device disconnected", "deviceDisconnected");
    const msg = new Uint8Array(MSG_LEN);
    msg.set(cmd);
    const bridge = window.AndroidVial;
    if (!bridge) throw new ProtocolError("Android USB bridge unavailable", "deviceDisconnected");
    const packetBase64 = btoa(String.fromCharCode(...msg));
    let lastError = "USB transaction failed";
    for (let attempt = 0; attempt < retries; attempt++) {
      if (this.disconnected) throw new ProtocolError("device disconnected", "deviceDisconnected");
      try {
        const result = JSON.parse(bridge.transact(packetBase64, timeoutMs));
        if (result?.ok && typeof result.data === "string") {
          const binary = atob(result.data);
          const bytes = new Uint8Array(binary.length);
          for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
          if (bytes.length !== MSG_LEN) throw new Error("Unexpected response length " + bytes.length);
          return bytes;
        }
        lastError = result?.error || lastError;
      } catch (err) {
        lastError = err instanceof Error ? err.message : String(err);
      }
      if (attempt + 1 < retries) await sleep(250);
    }
    const fatal = new ProtocolError(lastError, "commFailed");
    this.disconnected = true;
    this.onFatal?.(fatal);
    throw fatal;
  }

  async close(): Promise<void> {
    window.removeEventListener("vial-android-disconnect", this.handleDisconnect);
    this.onDisconnect = null;
    this.onFatal = null;
    this.disconnected = true;
    try { window.AndroidVial?.close(); } catch { /* Activity may already be gone. */ }
  }

  private handleDisconnect = (): void => {
    if (this.disconnected) return;
    this.disconnected = true;
    this.onFatal = null;
    this.onDisconnect?.();
  };
}

'''
    s = s.replace(anchor, adapter + anchor, 1)
transport.write_text(s, encoding="utf-8")
h = hook.read_text(encoding="utf-8")
old = "      const devices = await navigator.hid.getDevices();"
new = "      if (window.AndroidVial) return false;\n      const devices = await navigator.hid.getDevices();"
if "if (window.AndroidVial) return false;" not in h:
    if old not in h:
        raise SystemExit("auto-reconnect anchor not found; upstream changed")
    h = h.replace(old, new, 1)
hook.write_text(h, encoding="utf-8")

waiting = root / "src/components/connect/WaitingForConnection.tsx"
w = waiting.read_text(encoding="utf-8")
old_support = '  const [support] = useState(getSupportStatus);'
new_support = '  const [support] = useState<SupportStatus>(() => window.AndroidVial ? "supported" : getSupportStatus());'
if new_support not in w:
    if old_support not in w:
        raise SystemExit("WaitingForConnection support anchor not found; upstream changed")
    w = w.replace(old_support, new_support, 1)
waiting.write_text(w, encoding="utf-8")


vite_config = root / "vite.config.ts"
v = vite_config.read_text(encoding="utf-8")
old_vite = "export default defineConfig({"
new_vite = 'export default defineConfig({\\n  base: "./",'
if 'base: "./"' not in v:
    if old_vite not in v:
        raise SystemExit("vite.config.ts base anchor not found; upstream changed")
    v = v.replace(old_vite, new_vite, 1)
vite_config.write_text(v, encoding="utf-8")

print("Vialite Android USB transport patch applied.")
