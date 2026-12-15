// Lo que Android no deja ver a una app, con respuestas que bastan: sin esto
// Node se detiene al preguntar por la red o no cuenta ningún procesador.
const os = require("node:os");
const loopback = {
  lo: [{ address: "127.0.0.1", netmask: "255.0.0.0", family: "IPv4", mac: "00:00:00:00:00:00", internal: true, cidr: "127.0.0.1/8" }],
};
const { networkInterfaces, cpus } = os;
os.networkInterfaces = () => {
  try {
    const seen = networkInterfaces();
    return Object.keys(seen).length > 0 ? seen : loopback;
  } catch {
    return loopback;
  }
};
os.cpus = () => {
  const seen = cpus();
  if (seen.length > 0) return seen;
  return Array.from({ length: os.availableParallelism() }, () => ({ model: "phone", speed: 0, times: { user: 0, nice: 0, sys: 0, idle: 0, irq: 0 } }));
};
