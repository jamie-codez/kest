// A real Socket.IO client (the official npm package) exercising a Kest server. Prints one JSON object of what it saw.
// Run by SocketIoTest only when `npm install socket.io-client@4` has been done in examples/platform-tests/build/sio-client.
const { io } = require("socket.io-client");
const port = process.argv[2];
const out = { events: [] };
const opts = (name) => ({ transports: ["websocket"], query: name ? { name } : {}, reconnection: false, timeout: 5000 });
const wait = (ms) => new Promise((r) => setTimeout(r, ms));
const connected = (s) => new Promise((res, rej) => { s.on("connect", () => res()); s.on("connect_error", (e) => rej(e)); });

(async () => {
  const ann = io(`http://localhost:${port}/chat`, opts("ann"));
  const bob = io(`http://localhost:${port}/chat`, opts("bob"));
  await Promise.all([connected(ann), connected(bob)]);
  out.connected = true; out.sidDiffer = ann.id !== bob.id && !!ann.id;
  bob.on("message", (m) => out.events.push({ who: "bob", event: "message", m }));
  ann.on("message", (m) => out.events.push({ who: "ann", event: "message", m }));

  out.echo = await new Promise((res) => ann.emit("echo", "hi there", res));          // the acknowledgement carries the handler's return value
  ann.emit("join", "room1"); bob.emit("join", "room1"); await wait(300);
  ann.emit("say", { room: "room1", text: "yo" }); await wait(300);

  out.badNamespace = await new Promise((res) => { const s = io(`http://localhost:${port}/nope`, opts("x")); s.on("connect_error", (e) => { res(e.message); s.close(); }); s.on("connect", () => res("connected")); });
  out.refused = await new Promise((res) => { const s = io(`http://localhost:${port}/chat`, opts(null)); s.on("disconnect", (reason) => res(reason)); setTimeout(() => res("timeout"), 4000); });
  ann.close(); bob.close(); await wait(200);
  console.log(JSON.stringify(out)); process.exit(0);
})().catch((e) => { console.log(JSON.stringify({ error: String((e && e.message) || e) })); process.exit(1); });
