import { useEffect, useState } from 'react';
import type { FormEvent } from 'react';
import { ApiError, categories, label, write } from './api';
import { Notice, useDateTime, useLoad } from './ui';
import type { Scope } from './ui';

type Document = {
  id: string; title: string; category: string; kind: string; sourceName: string; status: string;
  createdAt: string; profile: string | null; errorCode: string | null; chunkCount: number; chunkSize: number; overlap: number;
};
type Preview = { document: Document; text: string | null };
type Search = { profile: string; hits: {
  documentId: string; chunkId: string; title: string; category: string; ordinal: number; content: string; score: number;
}[] };

const kinds = ['FAQ','POLICY','ARTICLE'];
const statuses = ['QUEUED','PROCESSING','READY','FAILED'];
const processing = (status: string) => status === 'QUEUED' || status === 'PROCESSING';
const profileName = (profile: string) => profile.startsWith('mock-') ? 'Simulated search index' : 'Hosted search index';

function Choices({ name, items, initial, all }: {
  name: string; items: string[]; initial?: string; all?: boolean;
}) {
  return <label>{label(name)}<select name={name} defaultValue={all ? '' : initial ?? items[0]}>
    {all && <option value="">All</option>}
    {items.map(item => <option key={item} value={item}>{item === 'FAQ' ? item : label(item)}</option>)}
  </select></label>;
}

function readEdit(data: FormData) {
  return {
    title: String(data.get('title')), category: String(data.get('category')), kind: String(data.get('kind')),
    chunkSize: Number(data.get('chunkSize')), overlap: Number(data.get('overlap')),
  };
}

export function KnowledgeBase({ scope, writable }: { scope: Scope; writable: boolean }) {
  const dateTime = useDateTime();
  const base = scope.api + '/knowledge';
  const [filter, setFilter] = useState('');
  const [selected, select] = useState<string>();
  const [mode, setMode] = useState<'manual'|'upload'|'edit'>();
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<{ text: string; error?: boolean }>();
  const [confirm, setConfirm] = useState(false);
  const [search, setSearch] = useState<Search>();
  const [searched, setSearched] = useState(false);
  const list = useLoad<Document[]>(base + '/documents' + filter);
  const preview = useLoad<Preview>(selected ? base + '/documents/' + selected : '');
  const item = preview.data?.document;

  useEffect(() => {
    if (!list.data?.some(doc => processing(doc.status)) && !(item && processing(item.status))) return;
    const timer = window.setTimeout(() => { list.retry(); if (selected && !mode) preview.retry(); },1500);
    return () => window.clearTimeout(timer);
  }, [list.data,item,selected,mode]);

  async function act(run: () => Promise<void>, message: string) {
    setBusy(true);
    setNotice(undefined);
    try {
      await run();
      setNotice({ text: message });
    } catch (error) {
      if (error instanceof ApiError && error.status === 401) window.location.replace('/#signin');
      else setNotice({ error: true, text: error instanceof Error ? error.message : 'The operation failed.' });
    } finally { setBusy(false); }
  }

  function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const editing = mode === 'edit';
    const uploading = mode === 'upload';
    const text = String(data.get('text') ?? '');
    const payload = uploading ? data : {
      ...readEdit(data), text: editing && !text.trim() ? null : text,
    };
    void act(async () => {
      const path = editing ? '/documents/' + selected : uploading ? '/documents/upload' : '/documents';
      const result: Preview = await (await write(base + path,editing ? 'PATCH' : 'POST',payload)).json();
      select(result.document.id);
      if (selected === result.document.id) preview.retry();
      list.retry();
      setSearch(undefined);
      setSearched(false);
      setMode(undefined);
    }, 'Document queued for indexing.');
  }

  return <div className="ws-detail kb">
    {notice && <Notice error={notice.error}>{notice.text}</Notice>}
    <section className="ws-panel">
      <header className="ws-panel-header"><h2>Documents</h2>
        {writable && <div className="kb-actions">
          <button className="ws-button ws-outline" onClick={() => setMode('manual')}>Create document</button>
          <button className="ws-button" onClick={() => setMode('upload')}>Upload document</button>
        </div>}
      </header>
      <form className="kb-filters" onSubmit={event => {
        event.preventDefault();
        const params = new URLSearchParams();
        new FormData(event.currentTarget).forEach((value,key) => { if (value) params.set(key,String(value)); });
        setFilter('?' + params.toString());
      }}>
        <label>Title<input name="q" maxLength={180} placeholder="Search documents"/></label>
        <Choices name="category" items={categories} all/><Choices name="status" items={statuses} all/>
        <Choices name="kind" items={kinds} all/><button className="ws-button ws-outline">Filter</button>
      </form>
      {list.error ? <Notice error retry={list.retry}>{list.error}</Notice> : !list.data ? <Notice>Loading documents…</Notice> :
        !list.data.length ? <Notice>No documents match these filters.</Notice> :
        <div className="ws-table-wrap"><table className="ws-table"><thead><tr>
          {['Document','Category','Added','Status','Chunks'].map(name => <th key={name} scope="col">{name}</th>)}
        </tr></thead><tbody>{list.data.map(doc => <tr key={doc.id}>
          <td><button className="kb-document-link" type="button" onClick={() => {
            select(doc.id); setMode(undefined); setConfirm(false);
          }}>{doc.title}</button><small>{doc.kind} · {doc.sourceName}</small></td>
          <td>{label(doc.category)}</td><td>{dateTime(doc.createdAt)}</td>
          <td><span className="ws-chip">{label(doc.status)}</span></td><td>{doc.chunkCount}</td>
        </tr>)}</tbody></table></div>}
    </section>
    {mode && <form key={mode + (mode === 'edit' ? selected : '')} className="ws-panel ws-form" onSubmit={save}>
      <header className="ws-panel-header"><h2>{mode === 'edit' ? 'Edit document' : mode === 'upload' ? 'Upload document' : 'Create document'}</h2></header>
      <div className="ws-form-grid">
        <label className="ws-full">Title<input name="title" required maxLength={180} defaultValue={mode === 'edit' ? item?.title : ''}/></label>
        <Choices name="category" items={categories} initial={mode === 'edit' ? item?.category : 'GENERAL'}/>
        <Choices name="kind" items={kinds} initial={mode === 'edit' ? item?.kind : 'ARTICLE'}/>
        {mode === 'upload' ? <label className="ws-full">PDF, TXT or Markdown · 2 MB maximum
          <input name="file" type="file" accept=".pdf,.txt,.md,.markdown" required/></label> :
          <label className="ws-full">{mode === 'edit' ? 'Replace text (optional)' : 'Text'}
          <textarea name="text" required={mode === 'manual'} maxLength={80000} rows={5}/></label>}
        <label>Chunk size<input type="number" name="chunkSize" required min={200} max={2000} defaultValue={mode === 'edit' ? item?.chunkSize : 700}/></label>
        <label>Overlap<input type="number" name="overlap" required min={0} max={300} defaultValue={mode === 'edit' ? item?.overlap : 100}/></label>
      </div>
      <div className="ws-form-actions"><button className="ws-button" disabled={busy}>Save and index</button>
        <button className="ws-button ws-outline" type="button" onClick={() => setMode(undefined)}>Cancel</button></div>
    </form>}
    {selected && <section className="ws-panel kb-preview">
      <header className="ws-panel-header"><h2>Document preview</h2>
        <button className="ws-button ws-outline" onClick={() => { select(undefined); setConfirm(false); setMode(undefined); }}>Close preview</button></header>
      {preview.error ? <Notice error retry={preview.retry}>{preview.error}</Notice> : !item ? <Notice>Loading preview…</Notice> : <>
        <h3>{item.title}</h3><p>{label(item.status)} · {item.chunkCount} chunks{item.profile && ' · ' + profileName(item.profile)}</p>
        {item.errorCode && <Notice error>{label(item.errorCode)}</Notice>}
        {preview.data?.text ? <pre>{preview.data.text}</pre> : <p>Extracted text appears after indexing.</p>}
        {writable && <div className="kb-actions">
          <button className="ws-button ws-outline" disabled={busy} onClick={() => setMode('edit')}>Edit</button>
          <button className="ws-button ws-outline" disabled={busy || processing(item.status)} onClick={() => void act(async () => {
            await write(base + '/documents/' + selected + '/reprocess','POST');
            list.retry(); preview.retry(); setSearch(undefined); setSearched(false);
          },'Document queued for reprocessing.')}>Reprocess</button>
          <button className="ws-button ws-outline" disabled={busy} onClick={() => setConfirm(true)}>Delete</button>
        </div>}
        {confirm && <div className="kb-confirm" role="group" aria-label="Confirm document deletion">
          <p>Delete this document and its searchable chunks?</p>
          <button className="ws-button" disabled={busy} onClick={() => void act(async () => {
            await write(base + '/documents/' + selected,'DELETE');
            select(undefined); setConfirm(false); setMode(undefined); list.retry(); setSearch(undefined); setSearched(false);
          },'Document deleted.')}>Confirm deletion</button>
          <button className="ws-button ws-outline" onClick={() => setConfirm(false)}>Keep document</button>
        </div>}
      </>}
    </section>}
    <section className="ws-panel">
      <header className="ws-panel-header"><div><h2>Test retrieval</h2><p>Search indexed knowledge in this workspace.</p></div></header>
      <form className="kb-filters" onSubmit={event => {
        event.preventDefault();
        const fields = new FormData(event.currentTarget);
        setSearched(false);
        setSearch(undefined);
        void act(async () => {
          const result: Search = await (await write(base + '/search','POST',{
            text: String(fields.get('text')), topK: Number(fields.get('topK')), threshold: Number(fields.get('threshold')),
          })).json();
          setSearch(result); setSearched(true);
        },'Retrieval complete.');
      }}>
        <label>Query<input name="text" required maxLength={3000} placeholder="Search your knowledge base"/></label>
        <label>Top results<input type="number" name="topK" min={1} max={10} defaultValue={3} required/></label>
        <label>Similarity threshold<input type="number" name="threshold" min={0.1} max={1} step={0.01} defaultValue={0.27} required/></label>
        <button className="ws-button" disabled={busy}>Run retrieval</button>
      </form>
      {searched && search && <div className="kb-hits">
        <p>{profileName(search.profile)}</p>
        {search.hits.length ? search.hits.map(hit => <article key={hit.chunkId}>
          <h3>{hit.title}</h3><small>Chunk {hit.ordinal} · {hit.score.toFixed(3)} relevance · {hit.chunkId}</small>
          <p>{hit.content}</p>
        </article>) : <Notice>No relevant knowledge found.</Notice>}
      </div>}
    </section>
  </div>;
}
