import { buildCatalogEntry } from './catalog.js';
import { restrictedNoProgram } from './checks.js';

// Merges APKMirror discovery with authoritative gplayapi results into catalog
// entries. gplayapi wins when present (it is Google's own data); otherwise the
// APKMirror "a beta build exists" signal stands.

/** @param discovered [{packageName, appName}]  @param gplayResults [{packageName, kind, versionCode, name, error}] */
export function mergeCatalogEntries(discovered, gplayResults) {
  const gplayByPackage = new Map();
  for (const result of gplayResults) {
    if (result && !result.error && !restrictedNoProgram(result) &&
        ['present', 'noProgram', 'missing'].includes(result.kind)) {
      gplayByPackage.set(result.packageName, result);
    }
  }
  const discoveredByPackage = new Map(discovered.map((d) => [d.packageName, d]));

  const packages = new Set([...discoveredByPackage.keys(), ...gplayByPackage.keys()]);
  const entries = [];
  for (const packageName of packages) {
    const gplay = gplayByPackage.get(packageName);
    const found = discoveredByPackage.get(packageName);
    if (gplay) {
      entries.push({
        packageName,
        appName: gplay.name || found?.appName || packageName,
        hasBeta: gplay.kind === 'present',
        productionVersionCode: gplay.versionCode,
        liveStatus: 'UNKNOWN',
        source: 'GPLAYAPI',
        notes: 'Confirmed via Google Play',
      });
    } else {
      entries.push(buildCatalogEntry({ packageName, appName: found?.appName || packageName }));
    }
  }
  return entries;
}
