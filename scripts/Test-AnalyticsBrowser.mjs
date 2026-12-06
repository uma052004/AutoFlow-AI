import { spawn } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { resolve, sep } from 'node:path';
import { setTimeout as pause } from 'node:timers/promises';

const root = process.cwd();
const profile = mkdtempSync(resolve(root, '.analytics-browser-'));
const chrome = spawn(process.env.ANALYTICS_CHROME_PATH ??
  'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe', [
  '--headless=new', '--no-first-run', '--disable-background-networking',
  '--remote-debugging-port=0', '--window-size=1440,900', '--user-data-dir=' + profile, 'about:blank',
], { stdio: 'ignore', windowsHide: true });
let launchError;
chrome.on('error', error => { launchError = error; });
let socket;
let command;

async function waitFor(check, description) {
  for (let attempt = 0; attempt < 100; attempt++) {
    const result = await check();
    if (result) return result;
    await pause(150);
  }
  throw new Error('Timed out waiting for ' + description);
}

try {
  const port = await waitFor(() => {
    if (launchError) throw launchError;
    try { return readFileSync(resolve(profile, 'DevToolsActivePort'), 'utf8').split('\n')[0]; }
    catch { return undefined; }
  }, 'Chrome DevTools');
  const targets = await (await fetch('http://127.0.0.1:' + port + '/json/list')).json();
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
  const kiosk = "document.querySelector('.analytics-kpi strong')?.textContent";
  const analyticsLink = "[...document.querySelectorAll('nav a')].find(a=>a.textContent.includes('Reports & Insights'))";
  const dateForm = "document.querySelector('.analytics-filter form')";
  const choose = (selector, name) => js("(()=>{const select=document.querySelector(" + JSON.stringify(selector) +
    ");select.value=[...select.options].find(x=>x.textContent.includes(" + JSON.stringify(name) +
    ")).value;select.dispatchEvent(new Event('change',{bubbles:true}));})()");
  async function dates(start, end) {
    await js(dateForm + ".elements.startDate.value=" + JSON.stringify(start) + ';' + dateForm +
      ".elements.endDate.value=" + JSON.stringify(end) + ';' + dateForm + ".querySelector('button').focus()");
    await key('Enter', 'Enter', 13, '\r');
  }

  const origin = process.env.AUTOFLOW_TEST_UI_URL ?? 'http://localhost:5173';
  await command('Page.navigate', { url: origin + '/#signin' });
  await expect("!!document.querySelector('#signin form')", 'sign-in');
  const password = readFileSync('.env', 'utf8').match(/^DEMO_PASSWORD=(.*)$/m)?.[1].trim();
  if (!password) throw new Error('Set DEMO_PASSWORD in the local .env.');
  await js("document.querySelector('[name=email]').value='northwind-reviewer@example.test';" +
    "document.querySelector('[name=password]').value=" + JSON.stringify(password) +
    ";document.querySelector('#signin form').requestSubmit()");
  const alpha = "[...document.querySelectorAll('button')].find(b=>b.textContent.includes('Analytics fixture Alpha'))";
  await expect('!!(' + alpha + ')', 'test workspace chooser');
  await js(alpha + '.click()');
  await expect('!!(' + analyticsLink + ')', 'auditor navigation');
  await js(analyticsLink + '.click()');
  await expect(kiosk + "==='0'", 'default real data');
  await dates('2001-03-04', '2001-03-04');
  await expect(kiosk + "==='3' && document.querySelector('.analytics-kpis').textContent.includes('50%') && " +
    "document.querySelector('.analytics-agent-scroll').textContent.includes('42 ms') && " +
    "document.querySelector('.analytics-period').textContent.includes('3 demo enquiries')", 'fixture KPI, agent and demo labels');
  console.log('PASS auditor navigation and real analytics metrics match fixture counts');

  await dates('2001-03-04', '2001-04-05');
  await expect("!!document.querySelector('.analytics-chart-pages button:last-child')", 'long range chart navigation');
  const chart = "document.querySelector('.analytics-bars')";
  await js(chart + ".querySelector('button').focus()");
  await key('ArrowRight', 'ArrowRight', 39);
  await expect("document.activeElement===" + chart + ".querySelectorAll('button')[1] && document.activeElement.getAttribute('aria-pressed')==='true'",
    'keyboard chart inspection');
  const later = "document.querySelector('.analytics-chart-pages button:last-child')";
  await js(later + '.focus()');
  await key('Enter', 'Enter', 13, '\r');
  await expect(chart + ".querySelectorAll('button').length===2 && document.activeElement===" + later +
    " && " + later + ".getAttribute('aria-disabled')==='true'", 'next chart window with retained focus');
  await js("document.querySelector('.analytics-chart-table summary').click()");
  await expect("document.querySelector('.analytics-chart-table').open && document.querySelectorAll('.analytics-daily-scroll tbody tr').length===33",
    'equivalent daily records table');
  console.log('PASS UTC date filtering, chart keyboard selection, chart windows and daily table');

  for (const width of [320, 390, 768]) {
    await command('Emulation.setDeviceMetricsOverride', { width, height: 900, deviceScaleFactor: 1, mobile: true });
    await expect("innerWidth===" + width + " && document.documentElement.scrollWidth<=" + width +
      " && document.querySelector('.analytics-agent-scroll').clientWidth>=1", 'responsive layout at ' + width);
  }
  console.log('PASS analytics layout at 320, 390 and 768 px with internally scrollable tables');

  await js("(()=>{const fetchReal=window.fetch.bind(window);let fail=true;window.fetch=(p,o)=>{if(fail&&String(p).includes('/analytics/dashboard')){fail=false;return new Promise(done=>{window.releaseAnalytics=()=>done(new Response(null,{status:503}));});}return fetchReal(p,o);};})()");
  await dates('2000-01-01', '2000-01-02');
  await expect("typeof window.releaseAnalytics==='function' && document.querySelector('.analytics [role=status]')?.textContent.includes('Loading reports') && !" + kiosk, 'pending state clears old metrics');
  await js('window.releaseAnalytics()');
  await expect("!!document.querySelector('.analytics [role=alert] button')", 'retryable error');
  await js("document.querySelector('.analytics [role=alert] button').focus()");
  await key('Enter', 'Enter', 13, '\r');
  await expect(kiosk + "==='0' && document.querySelector('.analytics').textContent.includes('No activity was recorded') && " +
    "document.activeElement===" + dateForm + ".querySelector('button')", 'empty result and restored focus');
  console.log('PASS loading, retry focus, error recovery and empty data');

  await dates('2001-03-04', '2001-03-04');
  await expect(kiosk + "==='3'", 'restore Alpha metrics');
  await choose('.ws-switch select', 'Analytics fixture Beta');
  await expect("location.pathname.endsWith('000000000020/analytics')",
    'workspace switch retaining Analytics');
  await expect(kiosk + "==='0'", 'new workspace clears Alpha range and metrics');
  await dates('2001-03-04', '2001-03-04');
  await expect(kiosk + "==='1' && document.querySelector('.analytics-kpis').textContent.includes('0%')", 'Beta metrics');
  await choose('.ws-switch select', 'Northwind Support');
  await expect("location.pathname.endsWith('/overview') && !!document.querySelector('.ws-switch select')", 'restricted workspace switch');
  const northwind = await js("document.querySelector('.ws-switch select').value");
  await command('Page.navigate', { url: origin + '/workspace/' + northwind + '/analytics' });
  await expect("document.querySelector('#workspace-content')?.textContent.includes('operator or auditor role to view reports') && !document.querySelector('.analytics-kpis')",
    'approver-only route access denied');
  console.log('PASS workspace switching isolates data and restricted role has no Analytics view');
} finally {
  if (command) await Promise.race([command('Browser.close').catch(() => {}), pause(1000)]);
  socket?.close();
  if (chrome.exitCode === null) chrome.kill();
  if (profile.startsWith(root + sep + '.analytics-browser-')) {
    for (let attempt = 0; attempt < 20; attempt++) {
      try { rmSync(profile, { recursive: true, force: true }); break; }
      catch (error) { if (attempt === 19) throw error; await pause(200); }
    }
  }
}
