// The bridge emits one JSON object per package. Incomplete evidence must never
// turn into a negative observation, even during a one-release TSV rollback.
import { execSync } from 'node:child_process';
import { stripVTControlCharacters } from 'node:util';

export function parseGplayLine(rawLine) {
  const line = rawLine.replace(/\r$/, '');
  if (!line.startsWith('{')) return legacyResult(line);
  let row;
  try {
    row = JSON.parse(line);
  } catch {
    return null;
  }
  const { packageName, kind, status, name, developer, icon, versionCode } = row;
  if (typeof packageName !== 'string' || !SAFE_PACKAGE_RE.test(packageName)) return null;
  if (kind === 'missing' && status === 404) return { packageName, kind, status };
  if ((kind === 'present' || kind === 'noProgram') && status === 200 &&
      typeof name === 'string' && name.trim() && !row.error &&
      (versionCode === undefined || Number.isSafeInteger(versionCode)) &&
      (developer === undefined || typeof developer === 'string') &&
      (icon === undefined || typeof icon === 'string')) {
    const details = { packageName, kind, name, developer, icon, versionCode };
    if (Number.isInteger(row.restriction)) details.restriction = row.restriction;
    return details;
  }
  const error = status && status !== 200 ? 'HTTP ' + status : row.error || 'invalid details';
  return { packageName, kind: 'error', error };
}

function legacyResult(line) {
  const [packageName, signal, ...parts] = line.split('\t');
  if (!signal || !SAFE_PACKAGE_RE.test(packageName)) return null;
  if (signal === 'available=true') {
    const field = key => parts.find(part => part.startsWith(key + '='))?.slice(key.length + 1);
    const code = Number(field('versionCode'));
    return {
      packageName, kind: 'present', name: field('name'), subscribed: field('subscribed') === 'true',
      versionCode: Number.isSafeInteger(code) ? code : undefined,
    };
  }
  // Old nulls conflate missing details and no program. Never infer a 404 from text.
  return { packageName, kind: 'error',
    error: signal.startsWith('ERROR ') ? signal.slice(6) : 'ambiguous legacy result' };
}

/** Package names reach this module from the hints Worker over the network, and
 *  the gradle command below runs through a shell where $(...) and backticks
 *  expand — so only plain Android package names may pass. */
export const SAFE_PACKAGE_RE = /^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z][a-zA-Z0-9_]*)+$/;

// Never log the exception message (includes the command), stdout or raw stderr.
// Redact before taking a tail so a cut through an address or token cannot leak it.
export function bridgeDiagnostic(error) {
  const exit = Number.isInteger(error.status) ? 'exit ' + error.status
    : /^SIG[A-Z]+$/.test(error.signal) ? error.signal
    : /^E[A-Z]+$/.test(error.code) ? error.code : 'unknown exit';
  const lines = stripVTControlCharacters(String(error.stderr ?? ''))
    .split(/^\* Try:/m, 1)[0].split(/\r?\n/)
    .map(line => line.trim()).filter(line => line && !line.startsWith('at '));
  const credential = /(?:token|authorization|bearer|password|secret|cookie|api[_-]?key|\bbasic|\bsid)\b.*|\bo?auth\s*[:=].*/i;
  const tail = lines.slice(-12).map(line => line
    .replace(credential, '[redacted]')
    .replace(/\S+/g, word => {
      // Keep ordinary diagnostic words, HTTP codes and Java error classes.
      // An unlabelled lowercase secret of up to 16 letters can pass as a word.
      if (word.length <= 16 && /^(?:[A-Z]?[a-z]+(?:-[a-z]+)?|[A-Z]{2,5}|\d{1,3})[.:]?$/.test(word)) {
        return word;
      }
      return /^[A-Za-z.]+(?:Exception|Error):?$/.test(word) ? word : '[redacted]';
    }))
    .join(' | ').replace(/(?:\[redacted\] ){2,}/g, '[redacted] ').slice(-480);
  return tail ? exit + ' — ' + tail : exit;
}

/**
 * Runs the JVM gplayapi tool for the given packages and returns parsed results.
 * Requires a built credentials file and a JDK; throws if the tool fails.
 */
export function runGplay(packages, { gradlew, projectRoot, javaHome, credsPath = '../.gplay.local', exec = execSync }) {
  if (packages.length === 0) return [];
  for (const packageName of packages) {
    if (typeof packageName !== 'string' || !SAFE_PACKAGE_RE.test(packageName)) {
      throw new Error(`unsafe package name refused: ${JSON.stringify(packageName)}`);
    }
  }
  // execSync (shell) so a Windows gradlew.bat works too; args are quoted because
  // paths and the package list contain spaces. Do not forward raw account diagnostics.
  const argString = [credsPath, ...packages].join(' ');
  const command =
    `"${gradlew}" -p "${projectRoot}/harvester/gplay" run --console=plain --quiet "--args=${argString}"`;
  const output = exec(command, {
    env: javaHome ? { ...process.env, JAVA_HOME: javaHome } : process.env,
    encoding: 'utf8',
    maxBuffer: 32 * 1024 * 1024,
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  return output.split(/\r?\n/).map(parseGplayLine).filter(Boolean);
}
