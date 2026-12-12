import { useState } from 'react';
import type { FormEvent } from 'react';
import { errorText, put, remove, useResource } from '../../learning/api';
import type { DeviceBinding } from '../../learning/api';
import { Issue, Loading } from '../../learning/Shared';

export const DevicePage = () => {
  const binding = useResource<DeviceBinding>('/api/account/device');
  const [deviceId, setDeviceId] = useState('');
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState('');
  const [error, setError] = useState('');

  async function bind(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const value = deviceId.trim();
    if (!value || busy) return;
    setBusy(true);
    setError('');
    setNotice('');
    try {
      const saved = await put<DeviceBinding>('/api/account/device', { deviceId: value });
      setDeviceId('');
      setNotice(`已绑定 ${saved.deviceId}。这台设备之后的听写会出现在当前账号的作答记录、诊断报告和补救推荐里。`);
      binding.reload();
    } catch (caught) {
      setError(errorText(caught));
    } finally {
      setBusy(false);
    }
  }

  async function unbind() {
    if (busy) return;
    setBusy(true);
    setError('');
    setNotice('');
    try {
      await remove<DeviceBinding>('/api/account/device');
      setNotice('已解绑。这台设备之后的听写会记在演示账号 device-demo 下。');
      binding.reload();
    } catch (caught) {
      setError(errorText(caught));
    } finally {
      setBusy(false);
    }
  }

  const current = binding.data;

  return (
    <div className="max-w-[760px] mx-auto pb-20">
      <div className="mb-8">
        <h1 className="text-[28px] font-bold text-[#1D1D1F] mb-2">设备绑定</h1>
        <p className="text-[14px] text-[#6E6E73] leading-relaxed">
          一台设备同一时间只绑定一个账号，一个账号同时只绑一台。绑定之后，这台设备上的听写作答、过程事件和补练会出现在当前账号里。
          还没有绑定的设备，听写会记在演示账号 device-demo 下。设备 ID 不能代替设备令牌。
        </p>
      </div>

      <section className="bg-white border border-[#E5E1D8] rounded-[16px] p-6 mb-6">
        <h2 className="text-[16px] font-bold mb-3">设备 ID 在哪里看</h2>
        <ul className="text-[14px] text-[#6E6E73] leading-relaxed list-disc pl-5 space-y-2">
          <li>语音服务日志里，设备连上时有一行 Headers。<code className="text-[#1D1D1F]">device-id</code> 就是要填的值，服务把它记在连接的 <code className="text-[#1D1D1F]">device_id</code>。</li>
          <li>OTA 日志里的「OTA请求设备ID」是同一个值。</li>
          <li>听写过程文件 <code className="text-[#1D1D1F]">data/dictation_logs</code> 里，每条 JSON 的 <code className="text-[#1D1D1F]">device</code> 字段也是它。</li>
          <li>设备配网页如果显示 device-id，填同一个。大小写不影响匹配。</li>
          <li>日志里如果只有 <code className="text-[#1D1D1F]">unknown-device</code>，说明这次连接没有带 device-id，这个值不能绑定。</li>
        </ul>
      </section>

      {binding.loading && <Loading />}
      {binding.error && <Issue message={binding.error} retry={binding.reload} />}
      {current && (
        <section className="bg-white border border-[#E5E1D8] rounded-[16px] p-6">
          {current.bound && current.deviceId ? (
            <div>
              <p className="text-[13px] font-bold text-[#86868B] mb-2">当前绑定</p>
              <p className="text-[20px] font-bold tracking-tight break-all mb-2">{current.deviceId}</p>
              {current.boundAt && (
                <p className="text-[13px] text-[#6E6E73] mb-5">
                  绑定时间 {new Date(current.boundAt).toLocaleString('zh-CN')}
                </p>
              )}
              <p className="text-[14px] text-[#6E6E73] mb-5">要换成另一台设备，请先解绑。</p>
              <button type="button" disabled={busy} onClick={unbind}
                className="px-4 py-2 border border-[#E5E1D8] rounded-[8px] text-[13px] font-bold disabled:opacity-50">
                {busy ? '请稍候…' : '解绑'}
              </button>
            </div>
          ) : (
            <form onSubmit={bind} className="grid gap-4">
              <label className="grid gap-2 text-[14px] font-bold">
                设备 ID
                <input value={deviceId} onChange={event => setDeviceId(event.target.value)}
                  name="deviceId" autoComplete="off" maxLength={128} required
                  placeholder="例如 3c:dc:75:62:b8:44"
                  className="font-normal px-3 py-2.5 border border-[#E5E1D8] rounded-[8px] text-[16px]" />
              </label>
              <button type="submit" disabled={busy || !deviceId.trim()}
                className="justify-self-start px-4 py-2 bg-[#1D1D1F] text-white rounded-[8px] text-[13px] font-bold disabled:opacity-50">
                {busy ? '请稍候…' : '绑定到当前账号'}
              </button>
            </form>
          )}
          {notice && <p className="mt-4 text-[14px] text-[#1D1D1F]" role="status">{notice}</p>}
          {error && <div className="mt-4"><Issue message={error} /></div>}
        </section>
      )}
    </div>
  );
};
