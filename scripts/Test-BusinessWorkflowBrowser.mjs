import { execFileSync } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import { spawn } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { resolve, sep } from 'node:path';
import { createServer } from 'node:net';
import { setTimeout as pause } from 'node:timers/promises';

// Run from the repository root with the local stack and built frontend preview running.
// This scenario retains its uniquely named synthetic enquiry and approval history.
const root = process.cwd();
const expectedProvider = process.argv.includes('--live-groq') ? 'llm' : 'mock';
const providerCheck = [
  'import os',
  `assert os.getenv('AI_PROVIDER', 'mock') == '${expectedProvider}', 'Unexpected drafting mode'`,
  "assert os.getenv('AI_EMBEDDING_PROVIDER', 'mock') == 'mock', 'Expected local embeddings'",
];
if (expectedProvider === 'llm') {
  providerCheck.push(
    "assert os.getenv('AI_LLM_ENDPOINT') == 'https://api.groq.com/openai/v1/chat/completions', 'Expected Groq endpoint'",
    "assert os.getenv('AI_LLM_MODEL') == 'openai/gpt-oss-20b', 'Unexpected Groq model'",
    "assert os.getenv('AI_LLM_API_KEY'), 'Groq key is missing'",
  );
}
execFileSync('docker', ['compose', 'exec', '-T', 'ai', 'python', '-c', providerCheck.join('\n')]);
const listener = createServer();
await new Promise((done, fail) => {
  listener.on('error', fail);
  listener.listen(0, '127.0.0.1', done);
});
const port = listener.address().port;
await new Promise(done => listener.close(done));
const profile = mkdtempSync(resolve(root, '.business-browser-'));
const chrome = spawn(process.env.AUTOFLOW_TEST_CHROME_PATH ??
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


  const origin = process.env.AUTOFLOW_TEST_UI_URL ?? 'http://127.0.0.1:4173';
  const password = readFileSync('.env', 'utf8').match(/^DEMO_PASSWORD=(.*)$/m)?.[1].trim();
  if (!password) throw Error('Demo credentials are required.');
  const issues = [];
  const receive = socket.onmessage;
  socket.onmessage = event => {
    const value = JSON.parse(event.data);
    if (value.method === 'Runtime.exceptionThrown') issues.push('Uncaught browser exception');
    if (value.method === 'Network.responseReceived') {
      const { status, url } = value.params.response;
      const path = new URL(url).pathname;
      if (path.startsWith('/api/v1') && status >= 400 && !(status === 401 && path === '/api/v1/me'))
        issues.push(status + ' ' + path);
    }
    receive(event);
  };
  await command('Runtime.enable');
  await command('Network.enable');
  const literal = JSON.stringify;
  const button = name => "[...document.querySelectorAll('button')].find(b=>b.textContent.trim()===" + literal(name) + ")";
  const link = name => "[...document.querySelectorAll('a')].find(a=>a.textContent.trim().endsWith(" + literal(name) + "))";
  async function click(selector, description) {
    await expect('Boolean(' + selector + ') && !(' + selector + ').disabled', description);
    await js(selector + '.click()');
  }
  async function login(email) {
    await expect("Boolean(document.querySelector('#signin form'))", 'sign-in form');
    await js("document.querySelector('[name=email]').value=" + literal(email) +
      ";document.querySelector('[name=password]').value=" + literal(password) +
      ";document.querySelector('#signin form').requestSubmit()");
    await click(button('Northwind Support'), 'Northwind workspace');
    await expect("location.pathname.endsWith('/overview')", 'workspace overview');
  }
  const get = path => js("(async()=>{const r=await fetch(" + literal('/api/v1' + path) +
    ");if(!r.ok)throw Error('API read failed');return r.json()})()");
  const sql = statement => JSON.parse(execFileSync('docker', ['compose', 'exec', '-T', 'db', 'psql',
    '-X', '-qAt', '-v', 'ON_ERROR_STOP=1', '-U', 'postgres', '-d', 'autoflow'], {
    input: statement, encoding: 'utf8', timeout: 15000,
  }).trim());
  const check = (condition, description) => {
    if (!condition) throw Error(description);
    console.log('PASS ' + description);
  };
  const validId = value => /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(value);

  await command('Page.navigate', { url: origin + '/#signin' });
  await login('operator@example.test');
  const rootPath = await js("location.pathname.slice(0, -'/overview'.length)");
  const org = rootPath.split('/').at(-1);
  if (!validId(org)) throw Error('Invalid fixture workspace ID.');
  const scope = '/orgs/' + org;
  const fixture = expectedProvider === 'llm' ? 'Groq live verification fixture' : 'Browser workflow fixture';
  const subject = '[' + fixture + ' ' + randomUUID() + '] Duplicate payment';
  await click(link('New enquiry'), 'new enquiry action');
  const form = "document.querySelector('.ws-form')";
  await expect('Boolean(' + form + ')', 'enquiry form');
  check(await js('!' + form + '.checkValidity()'), 'Required fields prevent an empty enquiry submission');
  await js("const f=" + form + ";f.elements.customerName.value='Synthetic Browser Customer';" +
    "f.elements.customerEmail.value='browser-workflow@example.test';f.elements.subject.value=" + literal(subject) +
    ";f.elements.message.value='I paid ₹5,000 for invoice INV-2026-1042 and the amount was deducted twice. Please investigate the duplicate payment and consider a refund.';f.requestSubmit()");
  await expect("document.querySelector('main h1')?.textContent==='Enquiry details'", 'new enquiry saved');
  const enquiry = await js("location.pathname.split('/').at(-1)");
  if (!validId(enquiry)) throw Error('Invalid created enquiry ID.');
  check((await get(scope + '/enquiries/' + enquiry)).enquiry.subject === subject, 'Browser enquiry creation persists through the API');

  await click(button('Start workflow'), 'start workflow');
  await waitFor(() => js("document.querySelector('.ws-ai-output')?.textContent.includes('Suggested Response') || " +
    "document.querySelector('.ws-ai-run-status strong')?.textContent === 'Failed'"), 'workflow result', 240);
  const runs = await get(scope + '/enquiries/' + enquiry + '/runs');
  const run = runs[0]?.id;
  if (!validId(run)) throw Error('Invalid workflow run ID.');
  const detail = await get(scope + '/runs/' + run);
  if (detail.run.state === 'FAILED') {
    throw Error('Workflow ' + run + ' failed with ' + detail.run.errorCode + ' after ' + detail.run.attempts + ' attempt(s).');
  }
  const result = detail.run.result;
  const disclosure = expectedProvider === 'llm' ? 'AI-generated draft' : 'Simulated recommendations';
  check(detail.run.state === 'SUCCEEDED' && result.provider === expectedProvider &&
    result.classification.category === 'BILLING' && result.classification.priority === 'HIGH' &&
    result.routing.department === 'Billing' && Boolean(result.response?.body) &&
    result.validation.outcome === 'AWAITING_APPROVAL' && result.validation.requiresHumanApproval &&
    await js("document.querySelector('.ws-ai-output')?.textContent.includes(" + literal(disclosure) + ")"),
  'Workflow classifies Billing, suggests High priority, routes, drafts and displays ' + disclosure);
  const sources = result.retrieval.sources;
  const citations = result.response.citations;
  check(citations.length > 0 && citations.length === sources.length &&
    new Set(citations).size === citations.length &&
    citations.every(id => sources.some(source => source.id === id && /refund|duplicate|billing/i.test(source.excerpt))),
  'Draft cites only relevant retrieved billing evidence');

  const pendingEnquiry = await get(scope + '/enquiries/' + enquiry);
  if (pendingEnquiry.enquiry.status !== 'AWAITING_APPROVAL' || !validId(pendingEnquiry.approvalId)) throw Error('Approval checkpoint missing.');
  const approval = pendingEnquiry.approvalId;
  await click(button('Sign out'), 'operator sign-out');
  await login('northwind-reviewer@example.test');
  await command('Page.navigate', { url: origin + rootPath + '/approvals/' + approval });
  await click(button('Approve'), 'approval action');
  await click(button('Confirm decision'), 'confirm approval');
  await expect("document.querySelector('.ws-case .ws-chip')?.textContent.includes('Approved')", 'approved UI state');
  const approved = await get(scope + '/approvals/' + approval);
  check(approved.state === 'APPROVED' && approved.enquiry.status === 'APPROVED',
    'Reviewer approval updates the API request and enquiry to Approved');
  await command('Page.reload');
  await expect("document.querySelector('.ws-case .ws-chip')?.textContent.includes('Approved')", 'approval survives reload');

  const db = sql("select json_build_object('status',e.status,'category',e.category,'priority',e.priority," +
    "'run',r.state,'provider',r.result->>'provider','approval',a.state," +
    "'scopedSources',(select count(*) from jsonb_array_elements(r.result#>'{retrieval,sources}') s where " +
    "exists(select 1 from workflow_policies p where p.org_id=e.org_id and p.id=(s->>'id')::uuid) or " +
    "exists(select 1 from knowledge_chunks c where c.org_id=e.org_id and c.id=(s->>'id')::uuid))," +
    "'decision',(select count(*) from approval_events x where x.org_id=e.org_id and x.approval_id=a.id and x.action='APPROVED')," +
    "'audit',(select count(*) from audit_events x where x.org_id=e.org_id and x.enquiry_id=e.id and x.event_name='APPROVAL_APPROVED')) " +
    "from enquiries e join workflow_runs r on r.org_id=e.org_id and r.enquiry_id=e.id " +
    "join approval_requests a on a.org_id=e.org_id and a.enquiry_id=e.id " +
    "where e.org_id='" + org + "' and e.id='" + enquiry + "' and r.id='" + run + "' and a.id='" + approval + "';");
  check(db.status === 'APPROVED' && db.category === 'BILLING' && db.run === 'SUCCEEDED' &&
    db.provider === expectedProvider && db.scopedSources === sources.length &&
    db.approval === 'APPROVED' && db.decision === 1 && db.audit === 1,
    'PostgreSQL persists the provider, tenant-scoped evidence, approval, enquiry status and activity event');
  console.log('Recorded enquiry priority: ' + db.priority + '; workflow suggestion: ' + result.classification.priority);

  await click(button('Sign out'), 'reviewer sign-out');
  await login('operator@example.test');
  const overview = await get(scope + '/overview');
  const counts = sql("select json_build_object('total',count(*),'statuses',coalesce((select json_object_agg(status,n) from " +
    "(select status,count(*) n from enquiries where org_id='" + org + "' group by status) s),'{}'::json)) from enquiries where org_id='" + org + "';");
  const equalCounts = (actual, expected) => [...new Set([...Object.keys(actual), ...Object.keys(expected)])]
    .every(k => (actual[k] ?? 0) === (expected[k] ?? 0));
  check(overview.total === counts.total && equalCounts(overview.statuses, counts.statuses) &&
    overview.recent.some(item => item.id === enquiry), 'Overview counts and recent enquiry reconcile with PostgreSQL');
  await expect("document.querySelector('.ws-metrics')?.textContent.includes(" + literal(counts.total.toLocaleString()) + ")", 'visible Overview total');
  await click(link('Activity Logs'), 'activity navigation');
  await expect("Boolean(document.querySelector('[name=search]'))", 'activity filters loaded');
  await js("const s=document.querySelector('[name=search]');s.value=" + literal(enquiry) + ";s.form.requestSubmit()");
  await expect("document.querySelector('.audit-records')?.textContent.toLowerCase().includes('approval approved')", 'approval event visible in Activity Logs');
  const utc = new Date(pendingEnquiry.enquiry.createdAt).toISOString().slice(0, 10);
  const query = '?startDate=' + utc + '&endDate=' + utc;
  const report = await get(scope + '/analytics/dashboard' + query);
  const reportDb = sql("select json_build_object('total',count(*),'approved',count(*) filter(where status='APPROVED')," +
    "'approvedDecisions',(select count(*) from approval_events where org_id='" + org +
    "' and action='APPROVED' and (occurred_at at time zone 'UTC')::date='" + utc + "')) from enquiries where org_id='" +
    org + "' and (created_at at time zone 'UTC')::date='" + utc + "';");
  check(report.enquiries.total === reportDb.total && report.enquiries.byStatus.APPROVED === reportDb.approved &&
    report.enquiries.dailyIntake[0].count === reportDb.total && report.approvals.decisionsByAction.APPROVED === reportDb.approvedDecisions,
    'Reports & Insights UTC intake, approved status and decision metrics reconcile with PostgreSQL' +
    ' (API: ' + [report.enquiries.total, report.enquiries.byStatus.APPROVED, report.approvals.decisionsByAction.APPROVED].join('/') +
    ', SQL: ' + [reportDb.total, reportDb.approved, reportDb.approvedDecisions].join('/') + ')');
  await click(link('Reports & Insights'), 'reports navigation');
  await expect("Boolean(document.querySelector('.analytics-filter form'))", 'report date controls');
  await js("const f=document.querySelector('.analytics-filter form');f.elements.startDate.value=" + literal(utc) +
    ";f.elements.endDate.value=" + literal(utc) + ";f.requestSubmit()");
  await expect("document.querySelector('.analytics-kpi strong')?.textContent===" + literal(reportDb.total.toLocaleString()), 'visible report matches SQL totals');
  check(issues.length === 0, 'No unexpected API errors or uncaught browser exceptions: ' + issues.join(', '));
  console.log('Synthetic browser workflow fixture retained: ' + enquiry);
} finally {
  if (command) await Promise.race([command('Browser.close').catch(() => {}), pause(1000)]);
  socket?.close();
  if (chrome.exitCode === null) chrome.kill();
  if (profile.startsWith(root + sep + '.business-browser-')) {
    for (let attempt = 0; attempt < 20; attempt++) {
      try { rmSync(profile, { recursive: true, force: true }); break; }
      catch (error) { if (attempt === 19) throw error; await pause(200); }
    }
  }
}
