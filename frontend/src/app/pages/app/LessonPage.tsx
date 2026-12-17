import { useEffect, useMemo, useState } from 'react';
import type { ReactNode } from 'react';
import { Link } from 'react-router';
import { errorText, post, put, request, useResource } from '../../learning/api';
import type { DeviceBinding, LessonTask, TextbookLessonDetail, TextbookSubject } from '../../learning/api';
import { Issue, Loading } from '../../learning/Shared';

export const LessonPage = () => {
  const tree = useResource<TextbookSubject[]>('/api/textbooks/tree');
  const binding = useResource<DeviceBinding>('/api/account/device');
  const [subjectId, setSubjectId] = useState<number | null>(null);
  const [editionId, setEditionId] = useState<number | null>(null);
  const [volumeId, setVolumeId] = useState<number | null>(null);
  const [lessonId, setLessonId] = useState<number | null>(null);
  const [detail, setDetail] = useState<TextbookLessonDetail | null>(null);
  const [selected, setSelected] = useState<number[]>([]);
  const [detailError, setDetailError] = useState('');
  const [draft, setDraft] = useState('');
  const [readOnly, setReadOnly] = useState(false);
  const [task, setTask] = useState<LessonTask | null>(null);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState('');
  const [error, setError] = useState('');

  const subject = tree.data?.find(item => item.id === subjectId) || null;
  const edition = subject?.editions.find(item => item.id === editionId) || null;
  const volume = edition?.volumes.find(item => item.id === volumeId) || null;
  const lesson = volume?.lessons.find(item => item.id === lessonId) || null;

  useEffect(() => {
    if (!lessonId) {
      setDetail(null);
      setSelected([]);
      return;
    }
    let cancelled = false;
    request<TextbookLessonDetail>(`/api/textbooks/lessons/${lessonId}`).then(data => {
      if (cancelled || !data) return;
      setDetail(data);
      setDraft(toDraft(data));
      setReadOnly(data.subjectCode !== 'english');
      setSelected(data.words.map((_, index) => index));
    }).catch(caught => {
      if (!cancelled) setDetailError(errorText(caught));
    });
    return () => { cancelled = true; };
  }, [lessonId]);

  useEffect(() => {
    let cancelled = false;
    request<LessonTask | null>('/api/lesson-tasks/current').then(data => {
      if (!cancelled && data) setTask(current => current ?? data);
    }).catch(() => undefined);
    return () => { cancelled = true; };
  }, []);

  useEffect(() => {
    if (!task || task.status === 'FINISHED') return;
    const timer = window.setInterval(() => {
      request<LessonTask>(`/api/lesson-tasks/${task.taskId}`).then(next => { if (next) setTask(next); }).catch(() => undefined);
    }, 1500);
    return () => window.clearInterval(timer);
  }, [task?.taskId, task?.status]);

  const played = useMemo(() => task?.words.filter(word => word.played).length || 0, [task]);

  function pickSubject(id: number) {
    const next = tree.data?.find(item => item.id === id);
    setSubjectId(id);
    setEditionId(next?.editions[0]?.id ?? null);
    setVolumeId(next?.editions[0]?.volumes[0]?.id ?? null);
    setLessonId(next?.editions[0]?.volumes[0]?.lessons[0]?.id ?? null);
    setError('');
    setNotice('');
  }

  function toggleWord(index: number) {
    setSelected(current => current.includes(index)
      ? current.filter(item => item !== index)
      : [...current, index].sort((left, right) => left - right));
  }

  async function start() {
    if (!lessonId || !detail || busy) return;
    const chosen = detail.words.filter((_, index) => selected.includes(index)).map(word => word.word);
    if (!chosen.length) {
      setError('请至少勾选一个词');
      return;
    }
    setBusy(true);
    setError('');
    setNotice('');
    try {
      const mode = subject?.code === 'english' && readOnly ? 'READ_ONLY' : 'VOICE';
      const body: { lessonId: number; mode: string; words?: string[] } = { lessonId, mode };
      if (chosen.length !== detail.words.length) body.words = chosen;
      const created = await post<LessonTask>('/api/lesson-tasks', body);
      setTask(created);
      setNotice(created.status === 'PENDING'
        ? '任务已交给绑定的小智。设备下次开口或主动拉取时会开始念。也可以对设备说「开始听写」。'
        : '听写已开始。');
    } catch (caught) {
      setError(errorText(caught));
    } finally {
      setBusy(false);
    }
  }

  async function command(action: string) {
    if (!task || busy) return;
    setBusy(true);
    setError('');
    try {
      setTask(await post<LessonTask>(`/api/lesson-tasks/${task.taskId}/command`, { action }));
    } catch (caught) {
      setError(errorText(caught));
    } finally {
      setBusy(false);
    }
  }

  async function save(verified: boolean) {
    if (!detail || busy) return;
    setBusy(true);
    setError('');
    setNotice('');
    try {
      const words = parseDraft(draft, detail.subjectCode === 'english');
      const saved = await put<TextbookLessonDetail>(`/api/textbooks/lessons/${detail.id}`, { verified, words });
      setDetail(saved);
      setDraft(toDraft(saved));
      setSelected(saved.words.map((_, index) => index));
      setNotice(verified ? '已保存，这一课标为已核对。' : '已保存，这一课仍是待核对。');
      tree.reload();
    } catch (caught) {
      setError(errorText(caught));
    } finally {
      setBusy(false);
    }
  }

  async function verifyBook(verified: boolean) {
    if (!volume || busy) return;
    setBusy(true);
    setError('');
    try {
      await put(`/api/textbooks/volumes/${volume.id}/verified`, { verified });
      setNotice(verified ? '这册教材已标为已核对。' : '这册教材改回待核对。');
      tree.reload();
    } catch (caught) {
      setError(errorText(caught));
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="max-w-[980px] mx-auto pb-20">
      <div className="mb-8">
        <h1 className="text-[28px] font-bold text-[#1D1D1F] mb-2">按课听写</h1>
        <p className="text-[14px] text-[#6E6E73] leading-relaxed">
          先选一课。词表来自公开教材整理，页面上标着「待核对」的还没跟人教纸质书逐条对过，改完可以标成已核对。
          点开始后，由当前账号绑定的小智逐个念词。语文只念词语，不听语音作答；写好后下一轮再在网页上拍照。
        </p>
      </div>

      {tree.loading && <Loading />}
      {tree.error && <Issue message={tree.error} retry={tree.reload} />}
      {binding.data && !binding.data.bound && (
        <div className="bg-white border border-[#E5E1D8] rounded-[16px] p-5 mb-6">
          <p className="text-[14px] text-[#1D1D1F] mb-3">当前账号还没有绑定小智设备，开始听写前要先绑定。</p>
          <Link to="/app/device" className="inline-block px-4 py-2 bg-[#1D1D1F] text-white rounded-[8px] text-[13px] font-bold">去绑定设备</Link>
        </div>
      )}

      {tree.data && (
        <section className="bg-white border border-[#E5E1D8] rounded-[16px] p-6 mb-6">
          <div className="grid md:grid-cols-2 gap-4">
            <Field label="科目">
              <select value={subjectId ?? ''} onChange={event => pickSubject(Number(event.target.value))} className={selectClass}>
                <option value="">请选择</option>
                {tree.data.map(item => <option key={item.id} value={item.id}>{item.name}</option>)}
              </select>
            </Field>
            <Field label="版本">
              <select value={editionId ?? ''} onChange={event => {
                const id = Number(event.target.value);
                setEditionId(id);
                const next = subject?.editions.find(item => item.id === id);
                setVolumeId(next?.volumes[0]?.id ?? null);
                setLessonId(next?.volumes[0]?.lessons[0]?.id ?? null);
              }} className={selectClass}>
                {(subject?.editions || []).map(item => <option key={item.id} value={item.id}>{item.name}</option>)}
              </select>
            </Field>
            <Field label="年级 / 册">
              <select value={volumeId ?? ''} onChange={event => {
                const id = Number(event.target.value);
                setVolumeId(id);
                const next = edition?.volumes.find(item => item.id === id);
                setLessonId(next?.lessons[0]?.id ?? null);
              }} className={selectClass}>
                {(edition?.volumes || []).map(item => (
                  <option key={item.id} value={item.id}>{item.title}{item.verified ? '' : ' · 待核对'}</option>
                ))}
              </select>
            </Field>
            <Field label="课 / 单元">
              <select value={lessonId ?? ''} onChange={event => setLessonId(Number(event.target.value))} className={selectClass}>
                {(volume?.lessons || []).map(item => (
                  <option key={item.id} value={item.id}>
                    {item.title}{item.wordCount ? `（${item.wordCount}）` : '（空）'}{item.verified ? '' : ' · 待核对'}
                  </option>
                ))}
              </select>
            </Field>
          </div>
          {volume && (
            <button type="button" disabled={busy} onClick={() => verifyBook(!volume.verified)}
              className="mt-4 text-[13px] font-bold text-[#1D1D1F] underline disabled:opacity-50">
              {volume.verified ? '把这册改回待核对' : '这册教材我已核对'}
            </button>
          )}
        </section>
      )}

      {detailError && <Issue message={detailError} />}
      {detail && (
        <section className="bg-white border border-[#E5E1D8] rounded-[16px] p-6 mb-6">
          <div className="flex flex-wrap items-center gap-3 mb-4">
            <h2 className="text-[20px] font-bold">{detail.title}</h2>
            <Badge text={detail.verified ? '已核对' : '待核对'} />
            {!detail.volumeVerified && <Badge text="教材待核对" />}
          </div>
          {!detail.words.length && (
            <p className="text-[14px] text-[#1D1D1F] mb-4">这课教材没有词语表，可以自己添加。</p>
          )}
          {detail.sourceNote && <p className="text-[14px] text-[#6E6E73] mb-4">{detail.sourceNote}</p>}
          {detail.words.length > 0 && (
            <>
              <label className="flex items-center gap-2 text-[14px] font-bold mb-3">
                <input type="checkbox" checked={selected.length === detail.words.length}
                  onChange={event => setSelected(event.target.checked ? detail.words.map((_, index) => index) : [])} />
                要听写的词，默认全选。取消勾选后只念剩下的词。
              </label>
              <ol className="grid sm:grid-cols-2 gap-2 mb-5">
                {detail.words.map((word, index) => (
                  <li key={word.id} className="border border-[#E5E1D8] rounded-[10px] px-3 py-2 text-[14px]">
                    <label className="flex items-start gap-2">
                      <input type="checkbox" className="mt-1" checked={selected.includes(index)}
                        onChange={() => toggleWord(index)} />
                      <span>
                        <span className="text-[#86868B] mr-2">{index + 1}</span>
                        <strong>{word.word}</strong>
                        {word.meaning && <span className="text-[#6E6E73]"> · {word.meaning}</span>}
                        {!word.verified && <span className="ml-2 text-[12px] text-[#86868B]">待核对</span>}
                      </span>
                    </label>
                  </li>
                ))}
              </ol>
            </>
          )}
          <label className="block text-[14px] font-bold mb-2">
            修改这一课的词语
            <textarea value={draft} onChange={event => setDraft(event.target.value)} rows={8}
              className="mt-2 w-full font-normal px-3 py-2 border border-[#E5E1D8] rounded-[8px] text-[14px]"
              placeholder={detail.subjectCode === 'english' ? 'science | 科学' : '一行一个词语'} />
          </label>
          <p className="text-[12px] text-[#86868B] mb-3">
            {detail.subjectCode === 'english' ? '英语一行一个：单词 | 中文。' : '语文一行一个词语。'}保存后替换这一课的词表。
          </p>
          <div className="flex flex-wrap gap-3">
            <button type="button" disabled={busy} onClick={() => save(false)} className={secondaryButton}>保存，仍为待核对</button>
            <button type="button" disabled={busy} onClick={() => save(true)} className={primaryButton}>保存并标为已核对</button>
          </div>
        </section>
      )}

      {lesson && (
        <section className="bg-white border border-[#E5E1D8] rounded-[16px] p-6">
          {subject?.code === 'english' && (
            <label className="flex items-center gap-2 text-[14px] mb-4">
              <input type="checkbox" checked={readOnly} onChange={event => setReadOnly(event.target.checked)} />
              只念不答，写完再拍照。不勾选时沿用英语语音拼写，由后端判分。
            </label>
          )}
          {subject?.code === 'yuwen' && (
            <p className="text-[14px] text-[#6E6E73] mb-4">语文只念词语，可以念两遍，不听孩子的语音作答。念完会提示到网页拍照。</p>
          )}
          <button type="button" disabled={busy || !selected.length || Boolean(task && task.status !== 'FINISHED')}
            onClick={start} className={primaryButton}>
            {busy ? '请稍候…' : selected.length && detail && selected.length !== detail.words.length
              ? `开始听写（${selected.length} 个词）` : '开始听写'}
          </button>
          {!detail?.words.length && <p className="mt-3 text-[14px] text-[#6E6E73]">这一课还没有词语，不能开始。</p>}
          {!!detail?.words.length && !selected.length && <p className="mt-3 text-[14px] text-[#6E6E73]">请至少勾选一个词。</p>}
        </section>
      )}

      {task && (
        <section className="bg-white border border-[#E5E1D8] rounded-[16px] p-6 mt-6">
          <h2 className="text-[20px] font-bold mb-2">听写进度</h2>
          <p className="text-[14px] mb-2">
            {task.textbookLabel} · {statusText(task.status)} · 已念 {played}/{task.wordCount}
            {task.listensForAnswer ? ' · 正在听语音拼写' : ' · 只念不答'}
          </p>
          <p className="text-[13px] text-[#86868B] mb-4">
            {task.gradingStatus === 'AWAITING_PHOTO' ? '已留下一份待拍照批改的词语清单。' : ''}
          </p>
          <ol className="space-y-2 mb-4">
            {task.words.map(word => (
              <li key={word.index} className={`px-3 py-2 rounded-[8px] text-[14px] border ${word.current ? 'border-[#1D1D1F] bg-[#F5F5F7]' : 'border-[#E5E1D8]'}`}>
                <span className="text-[#86868B] mr-2">{word.index + 1}</span>
                {word.word}{word.meaning ? ` · ${word.meaning}` : ''}
                <span className="ml-2 text-[12px] text-[#86868B]">{word.played ? '已念' : word.current ? '正在念' : '未念'}</span>
              </li>
            ))}
          </ol>
          {task.status === 'FINISHED' && (
            <Link to={`/app/grading/${task.taskId}`} className="inline-block mb-4 px-4 py-2 bg-[#1D1D1F] text-white rounded-[8px] text-[13px] font-bold">去拍照批改</Link>
          )}
          {task.status !== 'FINISHED' && (
            <div className="flex flex-wrap gap-3">
              <button type="button" disabled={busy || task.status === 'PAUSED'} onClick={() => command('pause')} className={secondaryButton}>暂停</button>
              <button type="button" disabled={busy || task.status !== 'PAUSED'} onClick={() => command('resume')} className={secondaryButton}>继续</button>
              <button type="button" disabled={busy} onClick={() => command('repeat')} className={secondaryButton}>重听本词</button>
              <button type="button" disabled={busy} onClick={() => command('finish')} className={secondaryButton}>结束</button>
            </div>
          )}
        </section>
      )}
      {notice && <p className="mt-4 text-[14px]" role="status">{notice}</p>}
      {error && <div className="mt-4"><Issue message={error} /></div>}
    </div>
  );
};

function toDraft(detail: TextbookLessonDetail) {
  if (detail.subjectCode === 'english') {
    return detail.words.map(word => `${word.word} | ${word.meaning}`).join('\n');
  }
  return detail.words.map(word => word.word).join('\n');
}

function parseDraft(text: string, english: boolean) {
  return text.split('\n').map(line => line.trim()).filter(Boolean).map(line => {
    if (!english) return { word: line, meaning: '' };
    const parts = line.split('|');
    return { word: (parts[0] || '').trim(), meaning: parts.slice(1).join('|').trim() };
  });
}

function statusText(status: string) {
  if (status === 'PENDING') return '等待设备开始';
  if (status === 'PLAYING') return '设备正在念';
  if (status === 'PAUSED') return '已暂停';
  if (status === 'FINISHED') return '已结束';
  return status;
}

function Badge({ text }: { text: string }) {
  return <span className="px-2 py-0.5 rounded-full bg-[#F5F5F7] text-[12px] font-bold text-[#6E6E73]">{text}</span>;
}

function Field({ label, children }: { label: string; children: ReactNode }) {
  return <label className="grid gap-2 text-[14px] font-bold">{label}{children}</label>;
}

const selectClass = 'font-normal px-3 py-2.5 border border-[#E5E1D8] rounded-[8px] text-[14px] bg-white';
const primaryButton = 'px-4 py-2 bg-[#1D1D1F] text-white rounded-[8px] text-[13px] font-bold disabled:opacity-50';
const secondaryButton = 'px-4 py-2 border border-[#E5E1D8] rounded-[8px] text-[13px] font-bold disabled:opacity-50';
