// Baut die Web-App: static/ wird kopiert, src/app.js und src/sw.js werden gebündelt.
//   node build.mjs          → dist/      (das, was ausgeliefert wird)
//   node build.mjs --dev    → dist-dev/  (Test-Bau: spricht mit den lokalen Firebase-Emulatoren und
//                                          einem nachgebauten Google-Server, siehe docs/WEB-APP.md)
import { build } from 'esbuild';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.dirname(fileURLToPath(import.meta.url));
const dev = process.argv.includes('--dev');
const out = path.join(root, dev ? 'dist-dev' : 'dist');

// Versionsnummer und „Was ist neu?“ teilt die Web-App mit der Android-App: version.properties und
// NEUES.md im Projektordner. Punkte mit „[App]“ gelten nur für die Android-App.
const project = path.join(root, '..');
const appVersion = /^versionName=(.+)$/m.exec(fs.readFileSync(path.join(project, 'version.properties'), 'utf8'))[1].trim();
function whatsNew(version) {
  const lines = fs.readFileSync(path.join(project, 'NEUES.md'), 'utf8').split(/\r?\n/);
  const start = lines.findIndex((line) => line.trim() === '## ' + version);
  const points = [];
  for (const line of start < 0 ? [] : lines.slice(start + 1)) {
    if (line.startsWith('## ')) break;
    const text = line.trim();
    if (text.startsWith('- ') && !text.startsWith('- [App] ')) points.push(text.slice(2).replace(/^\[Web\] /, ''));
  }
  return points;
}

// Adressen der Testumgebung; mit der Umgebungsvariable DZ_DEV (JSON) überschreibbar.
const devConfig = {
  auth: 'http://127.0.0.1:9099',
  dbHost: '127.0.0.1',
  dbPort: 9000,
  dbNamespace: 'dienstzeit-tracker-default-rtdb',
  authorize: 'http://127.0.0.1:8794/authorize',
  ...(process.env.DZ_DEV ? JSON.parse(process.env.DZ_DEV) : {}),
};

function walk(dir, base = '') {
  const files = [];
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const relative = base + '/' + entry.name;
    if (entry.isDirectory()) files.push(...walk(path.join(dir, entry.name), relative));
    else files.push(relative);
  }
  return files;
}

fs.rmSync(out, { recursive: true, force: true });
fs.cpSync(path.join(root, 'static'), out, { recursive: true });

await build({
  entryPoints: [path.join(root, 'src', 'app.js')],
  outfile: path.join(out, 'assets', 'app.js'),
  bundle: true,
  format: 'esm',
  target: ['es2020', 'safari15'],
  minify: !dev,
  sourcemap: dev ? 'inline' : false,
  legalComments: 'linked',
  define: {
    __DZ_DEV__: dev ? JSON.stringify(devConfig) : 'null',
    __DZ_VERSION__: JSON.stringify(appVersion),
    __DZ_WHATS_NEW__: JSON.stringify(whatsNew(appVersion)),
  },
  logLevel: 'warning',
});

// Der Service Worker hält alle Dateien der App vor. Seine Version ergibt sich aus ihrem Inhalt:
// Ändert sich irgendeine Datei, holt der Browser beim nächsten Start alles neu.
const files = walk(out).filter((file) => !file.endsWith('.LEGAL.txt')).sort();
const hash = crypto.createHash('sha256');
for (const file of files) hash.update(file).update(fs.readFileSync(path.join(out, file)));
const version = hash.digest('hex').slice(0, 12);
const cached = ['/', ...files.filter((file) => file !== '/index.html')];

await build({
  entryPoints: [path.join(root, 'src', 'sw.js')],
  outfile: path.join(out, 'sw.js'),
  bundle: true,
  format: 'iife',
  target: ['es2020', 'safari15'],
  minify: !dev,
  define: { __FILES__: JSON.stringify(cached) },
  logLevel: 'warning',
});
const swFile = path.join(out, 'sw.js');
fs.writeFileSync(swFile, fs.readFileSync(swFile, 'utf8').replace('__VERSION__', version));

const size = (file) => Math.round(fs.statSync(path.join(out, file)).size / 1024) + ' kB';
console.log(`${dev ? 'Test-Bau' : 'Bau'} ${version} → ${path.relative(root, out)}/  (app.js ${size('assets/app.js')}, ${cached.length} Dateien im Zwischenspeicher)`);
