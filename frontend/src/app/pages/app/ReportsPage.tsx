import { Link } from 'react-router';
import { useResource } from '../../learning/api';
import type { CauseCount, ErrorCause, LearningReport, MistakeReport, Remediation } from '../../learning/api';
import { Issue, Loading } from '../../learning/Shared';
import { ErrorModelSection } from './ErrorModelSection';

const causeTone: Record<ErrorCause, string> = {
  CANNOT_READ: 'bg-[#F8E8E4] text-[#8C3A32]',
  UNSTABLE: 'bg-[#F8F0DC] text-[#8A5A12]',
  CONFUSED: 'bg-[#E4EEF5] text-[#24516E]',
};

export const ReportsPage = () => {
  const report = useResource<LearningReport>('/api/practice/report');
  const remediation = useResource<Remediation>('/api/practice/remediation');
  const data = report.data;
  const wrong = data ? data.answered - data.correct : 0;
  return (
    <div className="max-w-[1100px] mx-auto pb-20">
      <div className="mb-8">
        <h1 className="text-[32px] font-bold text-[#1D1D1F]">诊断报告</h1>
        <p className="text-[14px] text-[#6E6E73] mt-2 max-w-3xl">按知识点汇总正确率，并为每道错题给出一个错因：不会读、掌握不扎实，或知识点混淆。数字来自已保存的作答，没有练习时这里是空的。</p>
        <p className="text-[13px] text-[#6E6E73] mt-2"><a href="#error-model" className="font-bold underline">错因模型分析</a>在本页下方，只解释规则错因，不改判分。</p>
      </div>
      {report.loading && <Loading />}
      {report.error && <Issue message={report.error} retry={report.reload} />}
      {data && !data.answered && (
        <div className="bg-white border border-[#E5E1D8] rounded-[16px] p-8">
          <p className="text-[16px] font-bold mb-2">还没有可以诊断的作答。</p>
          <p className="text-[14px] text-[#6E6E73] mb-4">做完一轮练习，或把设备绑到这个账号后，这里会列出知识点正确率、错因分布，以及错词和提示。</p>
          <div className="flex gap-3">
            <Link to="/app/practice" className="px-4 py-2 bg-[#1D1D1F] text-white rounded-[8px] text-[13px] font-bold">开始练习</Link>
            <Link to="/app/device" className="px-4 py-2 border border-[#E5E1D8] rounded-[8px] text-[13px] font-bold">绑定设备</Link>
          </div>
        </div>
      )}
      {data && data.answered > 0 && <>
        <div className="grid grid-cols-2 md:grid-cols-4 gap-4 mb-8">
          <Stat label="作答" value={String(data.answered)} />
          <Stat label="正确率" value={`${data.accuracy}%`} />
          <Stat label="平均用时" value={data.avgElapsedMs == null ? '—' : `${(data.avgElapsedMs / 1000).toFixed(1)} 秒`} />
          <Stat label="错题" value={String(wrong)} />
        </div>
        <section className="bg-white border border-[#E5E1D8] rounded-[16px] p-6 mb-8">
          <h2 className="text-[18px] font-bold mb-1">错因分布</h2>
          <p className="text-[13px] text-[#6E6E73] mb-4">只统计答错的题。答对不记错因。</p>
          {wrong === 0 ? <p className="text-[14px]">这些作答都对了，没有错因。</p> : (
            <ul className="space-y-3">
              {data.causes.map(cause => <CauseBar key={cause.code} cause={cause} total={wrong} />)}
            </ul>
          )}
        </section>
        <section className="bg-white border border-[#E5E1D8] rounded-[16px] p-6 mb-8">
          <h2 className="text-[18px] font-bold mb-1">补救推荐</h2>
          <p className="text-[13px] text-[#6E6E73] mb-4">{remediation.data?.note || '按最近的错因，用固定规则推荐下一题。'}</p>
          {remediation.loading && <Loading />}
          {remediation.error && <Issue message={remediation.error} retry={remediation.reload} />}
          {remediation.data && remediation.data.suggestions.length === 0 && (
            <p className="text-[14px]">最近没有需要补练的错题。</p>
          )}
          {remediation.data && remediation.data.suggestions.length > 0 && (
            <ul className="space-y-3">
              {remediation.data.suggestions.map(item => (
                <li key={`${item.cause}-${item.spelling}-${item.itemId}`} className="border border-[#E5E1D8] rounded-[12px] p-4">
                  <div className="flex flex-wrap items-center gap-2 mb-2">
                    <span className={`text-[12px] font-bold px-2 py-1 rounded-md ${causeTone[item.cause]}`}>{item.causeLabel}</span>
                    <strong lang="en">{item.spelling}</strong>
                    <span className="text-[13px] text-[#6E6E73]">写成 <span lang="en">{item.answer || '（空）'}</span></span>
                  </div>
                  <p className="text-[14px] font-bold mb-1">{item.strategyLabel}</p>
                  <p className="text-[14px] mb-1">下一题：<span lang="en">{item.practiceWord}</span>（{item.practiceMeaning}）</p>
                  <p className="text-[14px] text-[#6E6E73]">{item.prompt}</p>
                </li>
              ))}
            </ul>
          )}
        </section>
        <div className="space-y-4">
          {data.concepts.map(concept => (
            <article key={concept.code} className="bg-white border border-[#E5E1D8] rounded-[16px] p-6">
              <div className="flex justify-between gap-4 mb-3">
                <h2 className="text-[18px] font-bold">{concept.name}</h2>
                <span className="text-[14px] font-bold">{concept.accuracy}%</span>
              </div>
              <p className="text-[14px] text-[#6E6E73] mb-3">{concept.correct} / {concept.answered} 题正确 · 平均重听 {concept.avgRepeats.toFixed(1)} 次 · 平均用时 {concept.avgElapsedMs == null ? '—' : `${(concept.avgElapsedMs / 1000).toFixed(1)} 秒`}</p>
              <p className="text-[13px] text-[#6E6E73] mb-4">{concept.causes.map(cause => `${cause.label} ${cause.count}`).join(' · ')}</p>
              {concept.mistakes.length === 0 ? <p className="text-[14px]">这个知识点没有错词。</p> : (
                <ul className="space-y-3">
                  {concept.mistakes.map(mistake => <Mistake key={mistake.itemId} mistake={mistake} />)}
                </ul>
              )}
            </article>
          ))}
        </div>
        <p className="mt-6 text-[13px] text-[#86868B]">语音补练会在一轮设备听写结束后按上面的规则出题。网页练习结果里，漏写 e 仍可进入原来的同知识点补练。</p>
      </>}
      <ErrorModelSection />
    </div>
  );
};

function CauseBar({ cause, total }: { cause: CauseCount; total: number }) {
  const width = total === 0 ? 0 : Math.round(100 * cause.count / total);
  return (
    <li>
      <div className="flex justify-between text-[13px] mb-1">
        <span className="font-bold">{cause.label}</span>
        <span>{cause.count} 题</span>
      </div>
      <div className="h-2 rounded-full bg-[#F5F5F7] overflow-hidden">
        <div className="h-full bg-[#1D1D1F]" style={{ width: `${width}%` }} />
      </div>
    </li>
  );
}

function Mistake({ mistake }: { mistake: MistakeReport }) {
  const signals = [
    mistake.repeatCount > 0 ? `重听 ${mistake.repeatCount} 次` : '',
    mistake.pauseMs != null ? `停顿 ${(mistake.pauseMs / 1000).toFixed(1)} 秒` : '',
    mistake.responseMs != null ? `用时 ${(mistake.responseMs / 1000).toFixed(1)} 秒` : '',
    `接近程度 ${Math.round(mistake.nearMiss * 100)}%`,
  ].filter(Boolean).join(' · ');
  return (
    <li className="border border-[#E5E1D8] rounded-[12px] p-4">
      <div className="flex flex-wrap items-center gap-2 mb-2">
        <strong lang="en">{mistake.spelling}</strong>
        <span className="text-[13px] text-[#6E6E73]">写成 <span lang="en">{mistake.answer}</span></span>
        <span className={`text-[12px] font-bold px-2 py-1 rounded-md ${causeTone[mistake.errorCause]}`} title={mistake.rule}>{mistake.errorCauseLabel}</span>
      </div>
      {mistake.hint && <p className="text-[14px] mb-1">{mistake.hint}</p>}
      <p className="text-[12px] text-[#86868B]">{signals}</p>
    </li>
  );
}

function Stat({ label, value }: { label: string; value: string }) {
  return <div className="bg-white border border-[#E5E1D8] rounded-[12px] p-4"><span className="block text-[11px] font-bold text-[#86868B]">{label}</span><span className="text-[22px] font-bold">{value}</span></div>;
}
