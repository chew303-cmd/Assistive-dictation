import { useState } from 'react';
import { Link, useNavigate, useOutletContext } from 'react-router';
import { CartesianGrid, Line, LineChart, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts';
import { errorText, post, useResource } from '../../learning/api';
import type { LessonAction, ParentReport, ParentWord, User } from '../../learning/api';
import { Issue, Loading } from '../../learning/Shared';

const ranges = [
  { id: '7d', label: '最近 7 天' },
  { id: '30d', label: '最近 30 天' },
  { id: 'all', label: '全部' },
] as const;

const sourceLabel: Record<string, string> = {
  WEB: '网页',
  DEVICE: '设备',
  PHOTO: '拍照',
};

export const ParentReportPage = () => {
  const account = useOutletContext<User>();
  const navigate = useNavigate();
  const [range, setRange] = useState<(typeof ranges)[number]['id']>('7d');
  const report = useResource<ParentReport>(`/api/practice/parent-report?range=${range}`);
  const [busy, setBusy] = useState('');
  const [notice, setNotice] = useState('');
  const [actionError, setActionError] = useState('');
  const data = report.data;
  const name = account?.nickname || account?.username || '当前账号';
  const wrongGroups = data && !data.empty ? retryGroups(data.unmastered) : [];

  async function retryWrong(group: RetryGroup) {
    if (busy) return;
    setBusy(group.code);
    setNotice('');
    setActionError('');
    try {
      const body: { words: string[]; mode: string; subjectCode: string; title: string; lessonId?: number } = {
        words: group.words,
        mode: group.code === 'english' ? 'VOICE' : 'READ_ONLY',
        subjectCode: group.code,
        title: `${group.name}错词重练`,
      };
      if (group.lessonId) body.lessonId = Number(group.lessonId);
      await post('/api/lesson-tasks', body);
      navigate('/app/lesson');
    } catch (caught) {
      setActionError(errorText(caught));
    } finally {
      setBusy('');
    }
  }

  async function assign(action: LessonAction) {
    if (busy) return;
    setBusy(action.lessonId);
    setNotice('');
    setActionError('');
    try {
      await post('/api/lesson-tasks', { lessonId: Number(action.lessonId), mode: action.mode });
      setNotice(`已把「${action.title}」整课交给绑定的设备。设备连上或说「开始听写」后会开始念。`);
    } catch (caught) {
      setActionError(errorText(caught));
    } finally {
      setBusy('');
    }
  }

  return (
    <div className="parent-report max-w-[1100px] mx-auto pb-16">
      <div className="flex flex-col gap-4 md:flex-row md:items-end md:justify-between mb-6">
        <div>
          <h1 className="text-[28px] md:text-[32px] font-bold text-[#1D1D1F]">家长报告</h1>
          <p className="text-[14px] text-[#6E6E73] mt-2 max-w-3xl">
            {name} 的听写汇总。数字只来自这个账号已经保存的作答、按课听写和拍照批改。可以换最近 7 天、30 天或全部，也可以用浏览器打印。
          </p>
        </div>
        <button type="button" className="self-start px-4 py-2 border border-[#E5E1D8] rounded-[8px] text-[13px] font-bold bg-white"
          onClick={() => window.print()}>打印</button>
      </div>

      <div className="flex flex-wrap gap-2 mb-6" role="group" aria-label="时间范围">
        {ranges.map(item => (
          <button key={item.id} type="button" aria-pressed={range === item.id}
            className={`px-3 py-1.5 rounded-md text-[14px] font-bold ${range === item.id ? 'bg-[#1D1D1F] text-white' : 'bg-white border border-[#E5E1D8] text-[#1D1D1F]'}`}
            onClick={() => setRange(item.id)}>{item.label}</button>
        ))}
      </div>

      {report.loading && <Loading />}
      {report.error && <Issue message={report.error} retry={report.reload} />}
      {data && (
        <p className="text-[13px] text-[#6E6E73] mb-4">范围：{data.rangeLabel}{data.fromDate ? `（${data.fromDate} 至 ${data.toDate}）` : ''}</p>
      )}
      {data?.empty && (
        <div className="bg-white border border-[#E5E1D8] rounded-[16px] p-6 md:p-8">
          <p className="text-[16px] font-bold mb-2">这段时间还没有听写记录。</p>
          <p className="text-[14px] text-[#6E6E73] mb-4">{data.summary}</p>
          <div className="flex flex-wrap gap-3">
            <Link to="/app/lesson" className="px-4 py-2 bg-[#1D1D1F] text-white rounded-[8px] text-[13px] font-bold">按课听写</Link>
            <Link to="/app/device" className="px-4 py-2 border border-[#E5E1D8] rounded-[8px] text-[13px] font-bold">绑定设备</Link>
          </div>
        </div>
      )}
      {data && !data.empty && <>
        <section className="bg-white border border-[#E5E1D8] rounded-[16px] p-5 md:p-6 mb-6">
          <h2 className="text-[13px] font-bold text-[#86868B] mb-2">小结</h2>
          <p className="text-[16px] md:text-[18px] leading-relaxed">{data.summary}</p>
        </section>
        <div className="grid grid-cols-2 md:grid-cols-3 gap-3 md:gap-4 mb-6">
          <Stat label="听写次数" value={String(data.sessionCount)} note={data.remedialCount > 0 ? `含补练 ${data.remedialCount} 次` : ''} />
          <Stat label="作答词数" value={String(data.answered)} />
          <Stat label="正确率" value={data.answered ? percent(data.accuracy) : '—'} />
        </div>

        <section className="bg-white border border-[#E5E1D8] rounded-[16px] p-5 md:p-6 mb-6">
          <h2 className="text-[18px] font-bold mb-1">正确率趋势</h2>
          <p className="text-[13px] text-[#6E6E73] mb-4">按北京时间的每一天，只画有作答的日子。</p>
          {data.daily.length === 0 ? <p className="text-[14px]">这几天还没有逐词作答，所以没有趋势。</p> : (
            <>
              <div className="h-[220px] w-full min-w-0" role="img" aria-label="按天正确率">
                <ResponsiveContainer width="100%" height="100%">
                  <LineChart data={data.daily.map(day => ({ ...day, label: dayLabel(day.date) }))} margin={{ top: 8, right: 8, left: 0, bottom: 0 }}>
                    <CartesianGrid stroke="#E5E1D8" vertical={false} />
                    <XAxis dataKey="label" tick={{ fontSize: 12, fill: '#6E6E73' }} axisLine={false} tickLine={false} />
                    <YAxis domain={[0, 100]} width={36} tick={{ fontSize: 12, fill: '#6E6E73' }} axisLine={false} tickLine={false} />
                    <Tooltip formatter={(value) => [`${value}%`, '正确率']} />
                    <Line type="monotone" dataKey="accuracy" name="正确率" stroke="#1D1D1F" strokeWidth={2} dot={{ r: 3 }} />
                  </LineChart>
                </ResponsiveContainer>
              </div>
              <ul className="mt-4 flex flex-wrap gap-x-4 gap-y-1 text-[13px] text-[#6E6E73]">
                {data.daily.map(day => (
                  <li key={day.date}>{dayLabel(day.date)} {percent(day.accuracy)}（{day.correct}/{day.answered}）</li>
                ))}
              </ul>
            </>
          )}
        </section>

        <section className="mb-6">
          <h2 className="text-[18px] font-bold mb-3">按科目</h2>
          {data.subjects.length === 0 ? <p className="text-[14px] text-[#6E6E73]">还没有分到语文或英语的作答。</p> : (
            <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
              {data.subjects.map(subject => (
                <article key={subject.code} className="bg-white border border-[#E5E1D8] rounded-[16px] p-5">
                  <h3 className="text-[16px] font-bold mb-1">{subject.name}</h3>
                  <p className="text-[22px] font-bold">{subject.answered ? percent(subject.accuracy) : '—'}</p>
                  <p className="text-[13px] text-[#6E6E73] mt-1">{subject.sessionCount} 次听写 · 答对 {subject.correct} / {subject.answered}</p>
                </article>
              ))}
            </div>
          )}
        </section>

        <section className="bg-white border border-[#E5E1D8] rounded-[16px] p-5 md:p-6 mb-6">
          <h2 className="text-[18px] font-bold mb-1">按课成绩</h2>
          <p className="text-[13px] text-[#6E6E73] mb-4">按课听写按课文汇总。没有课文的英语词表练习单独列出。</p>
          {data.lessons.length === 0 ? <p className="text-[14px]">还没有可以按课汇总的作答。</p> : (
            <ul className="space-y-3">
              {data.lessons.map(lesson => (
                <li key={`${lesson.lessonId || 'unit'}-${lesson.title}`} className="border border-[#E5E1D8] rounded-[12px] p-4">
                  <div className="flex flex-wrap items-baseline justify-between gap-2">
                    <div>
                      <strong>{lesson.title}</strong>
                      <span className="ml-2 text-[12px] font-bold text-[#6E6E73]">{lesson.subjectName}</span>
                    </div>
                    <span className="text-[14px] font-bold">{lesson.answered ? percent(lesson.accuracy) : '还没作答'}</span>
                  </div>
                  <p className="text-[13px] text-[#6E6E73] mt-1">{lesson.label}</p>
                  {lesson.answered > 0 && <p className="text-[13px] mt-1">答对 {lesson.correct} / {lesson.answered}</p>}
                </li>
              ))}
            </ul>
          )}
        </section>

        <section className="bg-white border border-[#E5E1D8] rounded-[16px] p-5 md:p-6 mb-6">
          <h2 className="text-[18px] font-bold mb-1">拍照批改</h2>
          <p className="text-[13px] text-[#6E6E73] mb-4">每次批改留下的分数。改判之后这里是最新的分数。</p>
          {data.gradingHistory.length === 0 ? <p className="text-[14px]">还没有批改完的听写。听写结束后可以在作答记录里拍照。</p> : (
            <ul className="space-y-3">
              {data.gradingHistory.map(item => (
                <li key={item.taskId} className="border border-[#E5E1D8] rounded-[12px] p-4">
                  <div className="flex flex-wrap items-baseline justify-between gap-2">
                    <strong>{item.title || item.label}</strong>
                    <span className="text-[18px] font-bold">{percent(item.score)}</span>
                  </div>
                  <p className="text-[13px] text-[#6E6E73] mt-1">{item.subjectName} · 写对 {item.correct} / {item.total}{item.gradedAt ? ` · ${item.gradedAt.slice(0, 10)}` : ''}</p>
                  {item.comment && <p className="text-[14px] mt-1">{item.comment}</p>}
                  <Link to={`/app/grading/${item.taskId}`} className="inline-block mt-2 text-[13px] font-bold underline">查看这张批改</Link>
                </li>
              ))}
            </ul>
          )}
        </section>

        <section className="bg-white border border-[#E5E1D8] rounded-[16px] p-5 md:p-6 mb-6">
          <h2 className="text-[18px] font-bold mb-1">错因分布</h2>
          <p className="text-[13px] text-[#6E6E73] mb-4">英语用现有三档：不会读、掌握不扎实、知识点混淆。语文拍照没有字母错因，按批改里已经写下的漏字、多字、错字来数。</p>
          {data.answered - data.correct === 0 ? <p className="text-[14px]">这些作答都对了，没有错因。</p> : (
            <ul className="space-y-3">
              {data.causes.map(cause => <CauseBar key={cause.code} label={cause.label} count={cause.count} total={data.answered - data.correct} />)}
            </ul>
          )}
        </section>

        <section className="bg-white border border-[#E5E1D8] rounded-[16px] p-5 md:p-6 mb-6">
          <h2 className="text-[18px] font-bold mb-1">还没掌握的词</h2>
          <p className="text-[13px] text-[#6E6E73] mb-4">最近一次仍写错，或错过不止一次的词。左边是孩子的写法，右边是正确写法。</p>
          {data.unmastered.length === 0 ? <p className="text-[14px]">这段时间没有还要再练的词。</p> : (
            <ul className="space-y-3">
              {data.unmastered.map(word => (
                <li key={`${word.lessonId || 'unit'}-${word.spelling}`} className="border border-[#E5E1D8] rounded-[12px] p-4">
                  <div className="flex flex-wrap items-baseline gap-x-3 gap-y-1">
                    <strong>{word.spelling}</strong>
                    <span className="text-[14px]">写成「{word.writing || '（空）'}」</span>
                    <span className="text-[14px] text-[#6E6E73]">正确是「{word.spelling}」</span>
                  </div>
                  <p className="text-[12px] text-[#86868B] mt-1">
                    错过 {word.wrongCount} 次 / 共 {word.attemptCount} 次
                    · {word.lastWrong ? '最近一次仍错' : '最近一次写对了'}
                    · {sourceLabel[word.source] || word.source}
                    {word.subjectName ? ` · ${word.subjectName}` : ''}
                    {word.lessonTitle ? ` · ${word.lessonTitle}` : ''}
                  </p>
                </li>
              ))}
            </ul>
          )}
          {wrongGroups.length > 0 && (
            <div className="mt-5 space-y-3">
              <p className="text-[13px] text-[#6E6E73]">只把下面这些还没掌握的词交给设备。语文和英语分开下发。</p>
              {wrongGroups.map(group => {
                const label = wrongGroups.length > 1 ? `只重练${group.name}错词` : '只重练这些错词';
                return (
                  <div key={group.code} className="flex flex-col sm:flex-row sm:items-center gap-3">
                    <button type="button" disabled={busy === group.code}
                      className="px-4 py-2 bg-[#1D1D1F] text-white rounded-[8px] text-[13px] font-bold disabled:opacity-50"
                      onClick={() => retryWrong(group)}>
                      {busy === group.code ? '正在下发…' : label}
                    </button>
                    <span className="text-[13px] text-[#6E6E73]">{group.name} · {preview(group.words)}</span>
                  </div>
                );
              })}
            </div>
          )}
          {data.lessonActions.length > 0 && (
            <div className="mt-5 space-y-3">
              <p className="text-[13px] text-[#6E6E73]">也可以把这些词所在的整课再交给设备。</p>
              {data.lessonActions.map(action => (
                <div key={action.lessonId} className="flex flex-col sm:flex-row sm:items-center gap-3">
                  <button type="button" disabled={busy === action.lessonId}
                    className="px-4 py-2 bg-[#1D1D1F] text-white rounded-[8px] text-[13px] font-bold disabled:opacity-50"
                    onClick={() => assign(action)}>
                    {busy === action.lessonId ? '正在下发…' : `再听「${action.title}」`}
                  </button>
                  <span className="text-[13px] text-[#6E6E73]">涉及 {preview(action.words)}</span>
                </div>
              ))}
            </div>
          )}
          {data.unmastered.some(word => !word.lessonId) && (
            <p className="text-[13px] text-[#6E6E73] mt-4">
              没有课文的词来自词表练习或设备词表，会和同一科目的错词一起重练。
            </p>
          )}
          {notice && <p className="text-[14px] mt-4">{notice}</p>}
          {actionError && <p className="text-[14px] mt-4 text-[#8C3A32]">{actionError}</p>}
        </section>
      </>}
    </div>
  );
};

function CauseBar({ label, count, total }: { label: string; count: number; total: number }) {
  const width = total === 0 ? 0 : Math.round(100 * count / total);
  return (
    <li>
      <div className="flex justify-between text-[13px] mb-1">
        <span className="font-bold">{label}</span>
        <span>{count} 题</span>
      </div>
      <div className="h-2 rounded-full bg-[#F5F5F7] overflow-hidden">
        <div className="h-full bg-[#1D1D1F]" style={{ width: `${width}%` }} />
      </div>
    </li>
  );
}

function Stat({ label, value, note }: { label: string; value: string; note?: string }) {
  return (
    <div className="bg-white border border-[#E5E1D8] rounded-[12px] p-4">
      <span className="block text-[11px] font-bold text-[#86868B]">{label}</span>
      <span className="text-[22px] font-bold">{value}</span>
      {note && <span className="block text-[12px] text-[#6E6E73] mt-1">{note}</span>}
    </div>
  );
}

function percent(value: number | null) {
  if (value == null || Number.isNaN(value)) return '—';
  const rounded = Math.round(value * 10) / 10;
  return Number.isInteger(rounded) ? `${rounded.toFixed(0)}%` : `${rounded.toFixed(1)}%`;
}

function dayLabel(value: string) {
  const [, month, day] = value.split('-');
  return `${Number(month)}/${Number(day)}`;
}

type RetryGroup = { code: string; name: string; words: string[]; lessonId: string | null };

function retryGroups(words: ParentWord[]): RetryGroup[] {
  const buckets = new Map<string, ParentWord[]>();
  for (const word of words) {
    const code = word.subjectCode === 'english' || word.subjectCode === 'yuwen'
      ? word.subjectCode
      : (/[A-Za-z]/.test(word.spelling) ? 'english' : 'yuwen');
    const list = buckets.get(code) ?? [];
    list.push(word);
    buckets.set(code, list);
  }
  return [...buckets.entries()].map(([code, list]) => {
    const spellings: string[] = [];
    const seen = new Set<string>();
    for (const word of list) {
      const key = word.spelling.trim().toLowerCase();
      if (!key || seen.has(key)) continue;
      seen.add(key);
      spellings.push(word.spelling.trim());
    }
    const lessonIds = [...new Set(list.map(word => word.lessonId).filter((id): id is string => Boolean(id)))];
    const lessonId = lessonIds.length === 1 && list.every(word => word.lessonId === lessonIds[0]) ? lessonIds[0] : null;
    return { code, name: code === 'yuwen' ? '语文' : '英语', words: spellings, lessonId };
  }).filter(group => group.words.length > 0);
}

function preview(words: string[]) {
  const shown = words.slice(0, 4).join('、');
  return words.length > 4 ? `${shown} 等 ${words.length} 个` : shown;
}
