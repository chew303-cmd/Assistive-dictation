import { dateLabel, useResource } from '../../learning/api';
import type { ErrorCause, ErrorModelReport, ErrorModelShap } from '../../learning/api';
import { Issue, Loading } from '../../learning/Shared';

const causeOrder: ErrorCause[] = ['CANNOT_READ', 'UNSTABLE', 'CONFUSED'];

const causeLabel: Record<ErrorCause, string> = {
  CANNOT_READ: '不会读',
  UNSTABLE: '掌握不扎实',
  CONFUSED: '知识点混淆',
};

export function ErrorModelSection() {
  const model = useResource<ErrorModelReport>('/api/practice/error-model');
  const data = model.data;
  return (
    <section id="error-model" className="bg-white border border-[#E5E1D8] rounded-[16px] p-6 mt-8">
      <h2 className="text-[18px] font-bold mb-1">错因模型分析</h2>
      <p className="text-[13px] text-[#6E6E73] mb-4 max-w-3xl">
        LightGBM 用错题的知识点、拼写差异和过程数据去拟合规则已经给出的错因，再用 SHAP 看每个特征的贡献。听写判分、补练和设备绑定仍走原来的规则。
      </p>
      {model.loading && <Loading />}
      {model.error && <Issue message={model.error} retry={model.reload} />}
      {data && !data.available && (
        <div className="border border-dashed border-[#E5E1D8] rounded-[12px] p-6">
          <p className="text-[16px] font-bold mb-2">暂时没有可展示的分析结果。</p>
          <p className="text-[14px] text-[#6E6E73]">{data.disclaimer}</p>
        </div>
      )}
      {data && data.available && <Result data={data} />}
    </section>
  );
}

function Result({ data }: { data: ErrorModelReport }) {
  const synthetic = data.dataSource === 'synthetic';
  const ranked = data.shap.slice(0, 10);
  const max = ranked[0]?.meanAbsShap || 1;
  return (
    <div>
      <div className={`rounded-[12px] p-4 mb-4 ${synthetic ? 'bg-[#F8F0DC]' : 'bg-[#E7F6E4]'}`}>
        <p className="text-[13px] font-bold mb-1">{data.dataSourceLabel} · {data.sampleCount} 条错题{data.trainCount != null && data.testCount != null ? ` · 训练 ${data.trainCount} / 测试 ${data.testCount}` : ''}</p>
        <p className="text-[14px]">{data.disclaimer}</p>
        {data.note && <p className="text-[13px] text-[#6E6E73] mt-2">{data.note}</p>}
      </div>
      <p className="text-[13px] text-[#6E6E73] mb-4">
        {data.classes.map(item => `${item.label} ${item.count}`).join(' · ')}
        {data.knowledge.length > 0 && `。知识点：${data.knowledge.map(item => `${item.label} ${item.count}`).join(' · ')}`}
      </p>
      {data.metrics && (
        <>
          <div className="grid grid-cols-2 md:grid-cols-4 gap-4 mb-3">
            <Stat label="测试集拟合准确率" value={percent(data.metrics.accuracy)} />
            <Stat label="宏平均 F1" value={percent(data.metrics.macroF1)} />
            <Stat label="多数类基线" value={percent(data.metrics.majorityBaseline)} />
            <Stat label="训练集拟合准确率" value={percent(data.metrics.trainAccuracy)} />
          </div>
          <p className="text-[13px] text-[#6E6E73] mb-4">上表是测试集上对规则标签的拟合程度。模拟训练的数字不能用来填写申报书里的 70% 或 80%。真实错题够数后，用同一条命令可以改用真实数据重新训练。</p>
          <div className="overflow-x-auto mb-6">
            <table className="w-full text-[13px] border-collapse">
              <thead>
                <tr className="text-left text-[#86868B]">
                  <th className="font-bold py-2 pr-3">错因</th>
                  <th className="font-bold py-2 pr-3">精确率</th>
                  <th className="font-bold py-2 pr-3">召回率</th>
                  <th className="font-bold py-2 pr-3">F1</th>
                  <th className="font-bold py-2">测试条数</th>
                </tr>
              </thead>
              <tbody>
                {data.metrics.perClass.map(row => (
                  <tr key={row.code} className="border-t border-[#E5E1D8]">
                    <td className="py-2 pr-3 font-bold">{row.label}</td>
                    <td className="py-2 pr-3">{percent(row.precision)}</td>
                    <td className="py-2 pr-3">{percent(row.recall)}</td>
                    <td className="py-2 pr-3">{percent(row.f1)}</td>
                    <td className="py-2">{row.support}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </>
      )}
      <h3 className="text-[15px] font-bold mb-1">各错因贡献最大的特征</h3>
      <p className="text-[13px] text-[#6E6E73] mb-3">数字是该类输出上的平均绝对 SHAP。越大，表示这个特征越把模型推向该错因。</p>
      <div className="grid md:grid-cols-3 gap-3 mb-6">
        {causeOrder.map(code => (
          <div key={code} className="border border-[#E5E1D8] rounded-[12px] p-4">
            <h4 className="text-[14px] font-bold mb-2">{causeLabel[code]}</h4>
            <ol className="space-y-1 text-[13px]">
              {topFor(data.shap, code).map(feature => (
                <li key={feature.name} className="flex justify-between gap-3">
                  <span>{feature.label}</span>
                  <span className="text-[#6E6E73]">{(feature.byClass[code] ?? 0).toFixed(3)}</span>
                </li>
              ))}
            </ol>
          </div>
        ))}
      </div>
      <h3 className="text-[15px] font-bold mb-1">整体特征贡献</h3>
      <p className="text-[13px] text-[#6E6E73] mb-3">按平均绝对 SHAP 从高到低，列出前 {ranked.length} 个，共 {data.shap.length} 个特征。</p>
      <ul className="space-y-3">
        {ranked.map(feature => (
          <li key={feature.name}>
            <div className="flex justify-between text-[13px] mb-1 gap-3">
              <span className="font-bold">{feature.label}</span>
              <span>{feature.meanAbsShap.toFixed(3)}</span>
            </div>
            <div className="h-2 rounded-full bg-[#F5F5F7] overflow-hidden">
              <div className="h-full bg-[#1D1D1F]" style={{ width: `${Math.max(4, Math.round(100 * feature.meanAbsShap / max))}%` }} />
            </div>
          </li>
        ))}
      </ul>
      <p className="mt-4 text-[12px] text-[#86868B]">
        {data.model} · {data.explainer}
        {data.trainedAt ? ` · 训练于 ${dateLabel(data.trainedAt)}` : ''}
        {data.labelSource ? ` · ${data.labelSource}` : ''}
      </p>
    </div>
  );
}

function topFor(shap: ErrorModelShap[], code: ErrorCause) {
  return [...shap].sort((left, right) => (right.byClass[code] ?? 0) - (left.byClass[code] ?? 0)).slice(0, 3);
}

function percent(value: number) {
  return `${(value * 100).toFixed(1)}%`;
}

function Stat({ label, value }: { label: string; value: string }) {
  return (
    <div className="border border-[#E5E1D8] rounded-[12px] p-4">
      <span className="block text-[11px] font-bold text-[#86868B]">{label}</span>
      <span className="text-[22px] font-bold">{value}</span>
    </div>
  );
}
