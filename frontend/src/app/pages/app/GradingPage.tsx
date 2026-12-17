import { useEffect, useState } from 'react';
import type { FormEvent } from 'react';
import { Link, useNavigate, useParams } from 'react-router';
import { auth, errorText, post, put, request, upload } from '../../learning/api';
import { Issue, Loading } from '../../learning/Shared';

type WordMark = {
  position: number;
  expected: string;
  recognized: string;
  correct: boolean;
  detail: string;
  manual: boolean;
};
type Photo = { id: string; url: string };
type Grade = {
  taskId: string;
  textbookLabel: string;
  status: string;
  score: number | null;
  comment: string;
  words: WordMark[];
  photos: Photo[];
  subjectCode?: string;
  lessonId?: string | null;
};

export const GradingPage = () => {
  const { taskId } = useParams();
  const navigate = useNavigate();
  const [grade, setGrade] = useState<Grade | null>(null);
  const [error, setError] = useState('');
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [previews, setPreviews] = useState<string[]>([]);
  const [files, setFiles] = useState<File[]>([]);
  const [photos, setPhotos] = useState<string[]>([]);
  const [drafts, setDrafts] = useState<string[]>([]);

  useEffect(() => {
    if (!taskId) return;
    let cancelled = false;
    request<Grade>(`/api/grading/tasks/${taskId}`)
      .then(data => { if (!cancelled) { setGrade(data); setDrafts(data.words.map(word => word.recognized)); } })
      .catch(caught => { if (!cancelled) setError(errorText(caught)); })
      .finally(() => { if (!cancelled) setLoading(false); });
    return () => { cancelled = true; };
  }, [taskId]);

  useEffect(() => {
    if (!grade) return;
    let cancelled = false;
    Promise.all(grade.photos.map(photo => loadPhoto(photo.url))).then(urls => {
      if (!cancelled) setPhotos(urls);
    }).catch(() => undefined);
    return () => { cancelled = true; };
  }, [grade]);

  async function onFiles(list: FileList | null) {
    const chosen = Array.from(list || []).slice(0, 6);
    const compressed = await Promise.all(chosen.map(compress));
    setFiles(compressed);
    setPreviews(compressed.map(file => URL.createObjectURL(file)));
  }

  async function submit(event: FormEvent) {
    event.preventDefault();
    if (!taskId || !files.length || busy) return;
    setBusy(true);
    setError('');
    try {
      const body = new FormData();
      files.forEach(file => body.append('images', file, file.name));
      const next = await upload<Grade>(`/api/grading/tasks/${taskId}`, body);
      setGrade(next);
      setDrafts(next.words.map(word => word.recognized));
    } catch (caught) {
      setError(errorText(caught));
    } finally {
      setBusy(false);
    }
  }

  async function override(word: WordMark, correct: boolean) {
    if (!taskId || busy) return;
    setBusy(true);
    setError('');
    try {
      const next = await put<Grade>(`/api/grading/tasks/${taskId}/words/${word.position}`, {
        recognized: drafts[word.position - 1] ?? word.recognized,
        correct,
      });
      setGrade(next);
      setDrafts(next.words.map(item => item.recognized));
    } catch (caught) {
      setError(errorText(caught));
    } finally {
      setBusy(false);
    }
  }

  async function retryWrong() {
    if (!grade || busy) return;
    const words = [...new Set(grade.words.filter(word => !word.correct).map(word => word.expected.trim()).filter(Boolean))];
    if (!words.length) return;
    const subject = grade.subjectCode === 'english' || grade.subjectCode === 'yuwen'
      ? grade.subjectCode
      : (words.some(word => /[A-Za-z]/.test(word)) ? 'english' : 'yuwen');
    setBusy(true);
    setError('');
    try {
      const body: { words: string[]; subjectCode: string; mode: string; title: string; lessonId?: number } = {
        words,
        subjectCode: subject,
        mode: subject === 'english' ? 'VOICE' : 'READ_ONLY',
        title: '本次错词重练',
      };
      if (grade.lessonId) body.lessonId = Number(grade.lessonId);
      await post('/api/lesson-tasks', body);
      navigate('/app/lesson');
    } catch (caught) {
      setError(errorText(caught));
    } finally {
      setBusy(false);
    }
  }

  async function manual() {
    if (!taskId || !grade || busy) return;
    setBusy(true);
    setError('');
    try {
      const next = await request<Grade>(`/api/grading/tasks/${taskId}/manual`, {
        method: 'POST',
        body: JSON.stringify({ writings: drafts }),
      });
      setGrade(next);
      setDrafts(next.words.map(word => word.recognized));
    } catch (caught) {
      setError(errorText(caught));
    } finally {
      setBusy(false);
    }
  }

  if (loading) return <Loading />;

  return (
    <div className="max-w-[860px] mx-auto pb-24">
      <Link to="/app/records" className="text-[13px] font-bold text-[#6E6E73]">返回作答记录</Link>
      <h1 className="text-[28px] font-bold mt-3 mb-2">拍照批改</h1>
      <p className="text-[14px] text-[#6E6E73] mb-6">{grade?.textbookLabel}</p>
      {error && <div className="mb-4"><Issue message={error} /></div>}
      <form onSubmit={submit} className="bg-white border border-[#E5E1D8] rounded-[16px] p-5 mb-6">
        <label className="block text-[14px] font-bold mb-3">
          拍照或选择图片
          <input type="file" accept="image/*" capture="environment" multiple
            className="mt-2 block w-full text-[14px] font-normal"
            onChange={event => onFiles(event.target.files)} />
        </label>
        <p className="text-[12px] text-[#86868B] mb-3">可以一次选多张。手机会先把图片缩小再上传，每张不超过 6MB，最多 6 张。</p>
        {!!previews.length && (
          <div className="flex gap-2 overflow-x-auto mb-4">
            {previews.map(url => <img key={url} src={url} alt="待上传" className="h-28 rounded-[8px] border border-[#E5E1D8]" />)}
          </div>
        )}
        <button type="submit" disabled={busy || !files.length}
          className="px-4 py-2 bg-[#1D1D1F] text-white rounded-[8px] text-[13px] font-bold disabled:opacity-50">
          {busy ? '请稍候…' : '上传并批改'}
        </button>
        <button type="button" disabled={busy || !drafts.length} onClick={manual}
          className="ml-3 px-4 py-2 border border-[#E5E1D8] rounded-[8px] text-[13px] font-bold disabled:opacity-50">
          按填写的写法批改
        </button>
      </form>
      {grade && !!grade.words.length && (
        <section className="bg-white border border-[#E5E1D8] rounded-[16px] p-5 mb-6">
          {grade.status === 'GRADED' && <>
            <p className="text-[32px] font-bold">{formatScore(grade.score)} 分</p>
            <p className="text-[14px] text-[#6E6E73] mb-4">{grade.comment}</p>
          </>}
          <ul className="space-y-3">
            {grade.words.map((word, index) => (
              <li key={word.position} className="border border-[#E5E1D8] rounded-[12px] p-3">
                <div className="flex items-start justify-between gap-3">
                  <div className="flex-1">
                    <strong>{word.expected}</strong>
                    {grade.status === 'GRADED' && (
                      <span className={`ml-2 text-[13px] font-bold ${word.correct ? 'text-[#1D1D1F]' : 'text-[#9a3412]'}`}>
                        {word.correct ? '对' : '错'}
                      </span>
                    )}
                    {word.manual && <span className="ml-2 text-[12px] text-[#86868B]">已改判</span>}
                    <label className="block text-[13px] text-[#6E6E73] mt-2">
                      孩子的写法
                      <input value={drafts[index] ?? ''} onChange={event => setDrafts(current => current.map((item, i) => i === index ? event.target.value : item))}
                        className="mt-1 w-full font-normal px-3 py-2 border border-[#E5E1D8] rounded-[8px] text-[16px]" />
                    </label>
                    {grade.status === 'GRADED' && !word.correct && word.detail && <p className="text-[13px] mt-2">{word.detail}</p>}
                  </div>
                  {grade.status === 'GRADED' && (
                    <button type="button" disabled={busy} onClick={() => override(word, !word.correct)}
                      className="shrink-0 px-3 py-2 border border-[#E5E1D8] rounded-[8px] text-[12px] font-bold disabled:opacity-50">
                      {word.correct ? '改为错误' : '改为正确'}
                    </button>
                  )}
                </div>
              </li>
            ))}
          </ul>
          {grade.status === 'GRADED' && grade.words.some(word => !word.correct) && (
            <button type="button" disabled={busy} onClick={retryWrong}
              className="mt-4 px-4 py-2 bg-[#1D1D1F] text-white rounded-[8px] text-[13px] font-bold disabled:opacity-50">
              {busy ? '请稍候…' : '只重练本次错词'}
            </button>
          )}
          {grade.status === 'GRADED' && !!photos.length && (
            <div className="mt-5">
              <h2 className="text-[14px] font-bold mb-2">原图</h2>
              <div className="flex gap-2 overflow-x-auto">
                {photos.map(url => <img key={url} src={url} alt="听写原图" className="h-40 rounded-[8px] border border-[#E5E1D8]" />)}
              </div>
            </div>
          )}
        </section>
      )}
    </div>
  );
};

function formatScore(score: number | null) {
  if (score == null) return '—';
  return Number.isInteger(score) ? String(score) : score.toFixed(1);
}

async function compress(file: File) {
  const bitmap = await createImageBitmap(file);
  const scale = Math.min(1, 1600 / Math.max(bitmap.width, bitmap.height));
  const canvas = document.createElement('canvas');
  canvas.width = Math.max(1, Math.round(bitmap.width * scale));
  canvas.height = Math.max(1, Math.round(bitmap.height * scale));
  const context = canvas.getContext('2d');
  if (!context) return file;
  context.drawImage(bitmap, 0, 0, canvas.width, canvas.height);
  const blob = await new Promise<Blob | null>(resolve => canvas.toBlob(resolve, 'image/jpeg', 0.72));
  if (!blob) return file;
  return new File([blob], file.name.replace(/\.\w+$/, '') + '.jpg', { type: 'image/jpeg' });
}

async function loadPhoto(url: string) {
  const headers = new Headers();
  const token = auth.get();
  if (token) headers.set('Authorization', `Bearer ${token}`);
  const response = await fetch(url, { headers });
  if (!response.ok) throw new Error('照片打不开');
  return URL.createObjectURL(await response.blob());
}
