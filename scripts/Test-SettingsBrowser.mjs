import { spawn } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { resolve, sep } from 'node:path';
import { createServer } from 'node:net';
import { setTimeout as pause } from 'node:timers/promises';

const root = process.cwd();
const listener = createServer();
await new Promise((done, fail) => {
  listener.on('error', fail);
  listener.listen(0, '127.0.0.1', done);
});
const port = listener.address().port;
await new Promise(done => listener.close(done));
const profile = mkdtempSync(resolve(root, '.settings-browser-'));
const chrome = spawn(process.env.SETTINGS_CHROME_PATH ??
  'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe', [
  '--headless=new', '--no-first-run', '--disable-background-networking', '--disable-gpu', '--disable-extensions',
  '--remote-debugging-port=' + port, '--window-size=1440,900', '--user-data-dir=' + profile, 'about:blank',
], { stdio: ['ignore', 'ignore', 'pipe'], windowsHide: true });
let launchError;
let browserLog = '';
chrome.on('error', error => { launchError = error; });
chrome.stderr.on('data', chunk => { browserLog = (browserLog + chunk).slice(-1500); });
let socket;
let command;

async function waitFor(check, description, attempts = 100) {
  for (let attempt = 0; attempt < attempts; attempt++) {
    const result = await check();
    if (result) return result;
    await pause(150);
  }
  throw new Error('Timed out waiting for ' + description);
}

try {
  const targets = await waitFor(async () => {
    if (launchError) throw launchError;
    if (chrome.exitCode !== null) throw new Error('Browser exited before DevTools startup. ' + browserLog.trim());
    try {
      const response = await fetch('http://127.0.0.1:' + port + '/json/list', { signal: AbortSignal.timeout(500) });
      const pages = await response.json();
      return pages.some(target => target.type === 'page') ? pages : undefined;
    }
    catch { return undefined; }
  }, 'browser DevTools ' + browserLog.trim(), 180);
  socket = new WebSocket(targets.find(target => target.type === 'page').webSocketDebuggerUrl);
  await new Promise((done, fail) => { socket.onopen = done; socket.onerror = fail; });
  let nextId = 0;
  const pending = new Map();
  socket.onmessage = event => {
    const reply = JSON.parse(event.data);
    const callbacks = pending.get(reply.id);
    if (!callbacks) return;
    pending.delete(reply.id);
    if (reply.error) callbacks.fail(new Error(reply.error.message));
    else callbacks.done(reply.result);
  };
  command = (method, params = {}) => new Promise((done, fail) => {
    pending.set(++nextId, { done, fail });
    socket.send(JSON.stringify({ id: nextId, method, params }));
  });
  async function js(expression) {
    const reply = await command('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true });
    if (reply.exceptionDetails) throw new Error('Browser evaluation failed: ' + reply.exceptionDetails.text);
    return reply.result.value;
  }
  const expect = (expression, description) => waitFor(() => js(expression), description);
  async function key(key, code, windowsVirtualKeyCode, text = '') {
    const args = { key, code, windowsVirtualKeyCode };
    await command('Input.dispatchKeyEvent', { ...args, type: 'keyDown', text });
    await command('Input.dispatchKeyEvent', { ...args, type: 'keyUp' });
  }

  const [alpha, beta, adminEmail, memberEmail] = process.argv.slice(2);
  const password = readFileSync('.env', 'utf8').match(/^DEMO_PASSWORD=(.*)$/m)?.[1].trim();
  if (!password || !alpha || !beta || !adminEmail || !memberEmail) throw new Error('Run through Test-SettingsApi.ps1 -Browser.');
  const link = label => "[...document.querySelectorAll('nav a')].find(a=>a.textContent.trim().endsWith(" +
    JSON.stringify(label) + "))";
  const panel = label => 'document.querySelector(' + JSON.stringify('.settings-panel[aria-label="' + label + '"]') + ')';
  async function route(label) {
    await expect('!!(' + link(label) + ')', label + ' navigation');
    await js(link(label) + '.click()');
  }
  async function login(email) {
    await expect("!!document.querySelector('#signin form')", 'sign-in');
    await js("document.querySelector('[name=email]').value=" + JSON.stringify(email) +
      ";document.querySelector('[name=password]').value=" + JSON.stringify(password) +
      ";document.querySelector('#signin form').requestSubmit()");
  }
  async function fill(form, field, value) {
    await js(form + '.elements[' + JSON.stringify(field) + '].value=' + JSON.stringify(value) +
      ';' + form + ".querySelector('button').focus()");
    await key('Enter', 'Enter', 13, '\r');
  }
  const origin = process.env.AUTOFLOW_TEST_UI_URL ?? 'http://localhost:5173';
  await command('Page.navigate', { url: origin + '/#signin' });
  await login(adminEmail);
  const chooseAlpha = "[...document.querySelectorAll('button')].find(b=>b.textContent.includes('Settings fixture Renamed'))";
  await expect('!!(' + chooseAlpha + ')', 'fixture chooser');
  await js(chooseAlpha + '.click()');
  await route('Settings');
  const profile = panel('Workspace profile');
  const preference = panel('My preferences');
  const departments = panel('Departments');
  const members = panel('Members');
  await expect("!!" + profile + "?.querySelector('form') && !!" + members, 'administrator controls');
  await fill(profile + ".querySelector('form')", 'name', 'Settings fixture Browser');
  await expect("document.querySelector('.ws-heading p')?.textContent==='Settings fixture Browser'", 'renamed shell');
  await expect(profile + "?.querySelector('[name=name]')?.value==='Settings fixture Browser'", 'reloaded profile version');
  console.log('PASS admin Settings navigation and keyboard save refresh the workspace label');

  const workspacePath = '/api/v1/orgs/' + alpha;
  await js("(async()=>{const path=" + JSON.stringify(workspacePath) +
    ";const current=await (await fetch(path+'/settings')).json();const csrf=await (await fetch('/api/v1/auth/csrf')).json();" +
    "const response=await fetch(path,{method:'PATCH',headers:{'Content-Type':'application/json',[csrf.headerName]:csrf.token}," +
    "body:JSON.stringify({name:'Settings fixture Concurrent',version:current.version})});if(!response.ok)throw Error('Conflict setup failed');})()");
  await fill(profile + ".querySelector('form')", 'name', 'Stale local name');
  await expect('!!' + profile + "?.querySelector('[role=alert] button')", 'stale version feedback and reload');
  await js(profile + ".querySelector('[role=alert] button').click()");
  await expect(profile + "?.querySelector('[name=name]')?.value==='Settings fixture Concurrent'", 'reloaded authoritative version');
  console.log('PASS stale write is rejected and reload retrieves the current workspace name');

  const prefForm = preference + ".querySelector('form')";
  await expect('!!' + prefForm, 'preferences loaded');
  await fill(prefForm, 'timezone', 'Pacific/Honolulu');
  await expect(preference + ".textContent.includes('Timezone preference saved')", 'saved timezone');
  await route('Customer Enquiries');
  await expect("!!document.querySelector('.ws-table tbody time')", 'operational record timestamp');
  await expect("(()=>{const time=document.querySelector('.ws-table tbody time');return time.textContent===new Intl.DateTimeFormat(undefined," +
    "{dateStyle:'medium',timeStyle:'short',timeZone:'Pacific/Honolulu'}).format(new Date(time.dateTime));})()", 'preferred timezone applied');
  await route('Settings');
  await expect(prefForm + "?.elements.timezone.value==='Pacific/Honolulu'", 'timezone state retained');
  await js('window.settingsBeforeReload = true');
  await command('Page.reload');
  await expect("!window.settingsBeforeReload && document.querySelector('.settings [name=timezone]')?.value==='Pacific/Honolulu'",
    'timezone loaded after full page reload');
  console.log('PASS personal timezone survives reload and formats an operational timestamp');

  const memberEditor = "[..." + members + ".querySelectorAll('details')].find(d=>d.textContent.includes(" +
    JSON.stringify(memberEmail) + "))";
  await expect('!!(' + memberEditor + ')', 'target member');
  await js(memberEditor + ".querySelector('summary').click();" + memberEditor +
    ".querySelector('[value=APPROVER]').checked=true;window.confirm=()=>true;" +
    memberEditor + ".querySelector('form').requestSubmit()");
  await expect('(' + memberEditor + ")?.querySelector('summary').textContent.includes('Approver')", 'updated member role');
  await js(departments + ".querySelector('summary').focus()");
  await key('Enter', 'Enter', 13, '\r');
  const deptForm = departments + ".querySelector('details form')";
  await expect(departments + ".querySelector('details').open", 'keyboard department disclosure');
  await fill(deptForm, 'name', 'Browser desk');
  const desk = "[..." + departments + ".querySelectorAll('details')].find(d=>d.querySelector('summary').textContent.includes('Browser desk'))";
  await expect('!!(' + desk + ')', 'department creation');
  await js(desk + ".querySelector('summary').click();" + desk + ".querySelector('[name=active]').checked=false;" +
    "window.confirm=()=>false;" + desk + ".querySelector('form').requestSubmit()");
  await expect('(' + desk + ")?.querySelector('summary').textContent.includes('Active')", 'cancelled deactivation');
  await js("window.confirm=()=>true;" + desk + ".querySelector('form').requestSubmit()");
  await expect('(' + desk + ")?.querySelector('summary').textContent.includes('Inactive')", 'confirmed deactivation');
  console.log('PASS member role update and department creation, confirmation and deactivation');

  for (const width of [320, 390, 768]) {
    await command('Emulation.setDeviceMetricsOverride', { width, height: 900, deviceScaleFactor: 1, mobile: true });
    await expect("innerWidth===" + width + " && document.documentElement.scrollWidth<=" + width, 'responsive layout at ' + width);
  }
  await js("(()=>{const select=document.querySelector('.ws-switch select');select.value=" + JSON.stringify(beta) +
    ";select.dispatchEvent(new Event('change',{bubbles:true}));})()");
  await expect("location.pathname.endsWith(" + JSON.stringify('/' + beta + '/settings') +
    ") && document.querySelector('.settings')?.textContent.includes('settings-fixture-beta') && " +
    "!document.querySelector('.settings').textContent.includes('Browser desk')", 'Settings workspace switch and isolation');
  console.log('PASS responsive Settings and tenant switch clear the previous workspace records');

  await js("document.querySelector('.ws-logout').click()");
  await login(memberEmail);
  const memberChoice = "[...document.querySelectorAll('button')].find(b=>b.textContent.includes('Settings fixture Concurrent'))";
  await expect('!!(' + memberChoice + ')', 'member chooser');
  await js(memberChoice + '.click()');
  await command('Emulation.clearDeviceMetricsOverride');
  await route('Settings');
  await expect(profile + "?.textContent.includes('read-only') && !" + members + " && !" + departments +
    " && !!" + preference + "?.querySelector('form')", 'member can edit only personal preferences');
  console.log('PASS a non-admin sees read-only workspace information and editable personal preferences');
} finally {
  if (command) await Promise.race([command('Browser.close').catch(() => {}), pause(1000)]);
  socket?.close();
  if (chrome.exitCode === null) chrome.kill();
  if (profile.startsWith(root + sep + '.settings-browser-')) {
    for (let attempt = 0; attempt < 20; attempt++) {
      try { rmSync(profile, { recursive: true, force: true }); break; }
      catch (error) { if (attempt === 19) throw error; await pause(200); }
    }
  }
}
