// Ojos server entry point.
import { loadConfig } from './config/env';
import { createContainer } from './container';
import { createHttpApp } from './adapters/http/app';

const log = (m: string) => console.log(`${new Date().toISOString()} ${m}`);

function main() {
  const config = loadConfig();
  if (!config.dataDir) log('WARNING: no DATA_DIR, data is lost on restart');
  if (!config.adminPasswordHash || !config.adminTotpSecret) log('WARNING: admin panel not configured (npm run admin:init)');
  if (!config.releasePublicKey) log('WARNING: without RELEASE_PUBLIC_KEY nothing can be published');

  const c = createContainer(config);
  const app = createHttpApp(c, config, (m) => log(`ERROR ${m}`), log);
  const server = app.listen(config.port, config.bindAddress, () => log(`Ojos listening on ${config.bindAddress}:${config.port}`));
  server.requestTimeout = 300_000;      // large release uploads
  server.headersTimeout = 20_000;
  server.keepAliveTimeout = 65_000;

  const tick = () => c.maintenance.run().catch((e) => log(`ERROR mantenimiento: ${e}`));
  void tick();
  setInterval(tick, 10 * 60_000).unref();

  const stop = () => { log('Parando'); server.close(() => process.exit(0)); setTimeout(() => process.exit(0), 5000).unref(); };
  process.on('SIGTERM', stop);
  process.on('SIGINT', stop);
}

main();
