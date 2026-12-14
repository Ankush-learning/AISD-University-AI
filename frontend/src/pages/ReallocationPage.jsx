import React, { useEffect, useState } from 'react';
import api from '../api/client';
import { RefreshCw, Zap, CheckCircle2, Clock } from 'lucide-react';

export default function ReallocationPage() {
  const [timetables, setTimetables] = useState([]);
  const [faculty, setFaculty] = useState([]);
  const [rooms, setRooms] = useState([]);
  const [selectedTtId, setSelectedTtId] = useState('');
  const [form, setForm] = useState({
    disruptionType: 'FACULTY_LEAVE',
    affectedFacultyId: '',
    affectedRoomId: '',
    affectedDayOfWeek: '',
    reason: 'Sudden medical leave / emergency cancellation',
  });
  const [loading, setLoading] = useState(false);
  const [result, setResult] = useState(null);
  const [history, setHistory] = useState([]);
  const [toast, setToast] = useState('');

  useEffect(() => {
    api.get('/timetables').then((r) => {
      setTimetables(r.data);
      if (r.data.length > 0) setSelectedTtId(String(r.data[0].id));
    });
    api.get('/faculty').then((r) => {
      setFaculty(r.data);
      if (r.data.length > 0) setForm((prev) => ({ ...prev, affectedFacultyId: String(r.data[0].id) }));
    });
    api.get('/rooms').then((r) => {
      setRooms(r.data);
      if (r.data.length > 0) setForm((prev) => ({ ...prev, affectedRoomId: String(r.data[0].id) }));
    });
  }, []);

  const loadHistory = (id) => {
    if (!id) return;
    api.get(`/timetables/${id}/reallocations`).then((r) => setHistory(r.data));
  };

  useEffect(() => { loadHistory(selectedTtId); }, [selectedTtId]);

  const handleRecommend = async (e) => {
    e.preventDefault();
    if (!selectedTtId) return;
    setLoading(true);
    setResult(null);
    setToast('');
    try {
      const payload = {
        disruptionType: form.disruptionType,
        affectedFacultyId: form.disruptionType === 'FACULTY_LEAVE' ? Number(form.affectedFacultyId) : null,
        affectedRoomId: form.disruptionType !== 'FACULTY_LEAVE' && form.affectedRoomId ? Number(form.affectedRoomId) : null,
        affectedDayOfWeek: form.affectedDayOfWeek ? Number(form.affectedDayOfWeek) : null,
        affectedSlotIds: [],
        reason: form.reason,
      };
      const { data } = await api.post(`/timetables/${selectedTtId}/reallocate/recommend`, payload);
      setResult(data);
    } catch (err) {
      setToast(err.response?.data?.message || 'Reallocation recommendation failed');
    } finally {
      setLoading(false);
    }
  };

  const handleApply = async (affected, cand) => {
    await api.post(`/timetables/${selectedTtId}/reallocate/apply`, {
      entryId: affected.entry_id,
      disruptionType: form.disruptionType,
      strategy: cand.strategy,
      reason: form.reason,
      substituteFacultyId: cand.substitute_faculty_id,
      alternateRoomId: cand.alternate_room_id,
      newStartSlotId: cand.new_start_slot_id,
      newOccupiedSlotIds: cand.new_occupied_slot_ids,
      responseTimeMs: result?.response_time_ms || 0,
    });
    setToast(`Applied ${cand.strategy} for ${affected.course_code} with 0 conflicts!`);
    loadHistory(selectedTtId);
  };

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h2 className="text-2xl font-bold text-slate-900">Dynamic Reallocation Module</h2>
          <p className="text-sm text-slate-500">Automatically recommend substitute faculty, alternate rooms, or zero-disruption moves within &lt; 10 seconds.</p>
        </div>
        <select value={selectedTtId} onChange={(e) => setSelectedTtId(e.target.value)} className="px-3 py-2 border rounded-md text-sm bg-white min-w-[260px]">
          {timetables.map((t) => <option key={t.id} value={t.id}>#{t.id} — {t.name} ({t.status})</option>)}
        </select>
      </div>

      {toast && <div className="p-3 bg-emerald-50 border border-emerald-200 text-emerald-800 text-sm rounded-md">{toast}</div>}

      <form onSubmit={handleRecommend} className="bg-white border border-slate-200 rounded-lg p-5 grid grid-cols-1 md:grid-cols-5 gap-3">
        <div>
          <label className="block text-xs font-medium text-slate-600 mb-1">Disruption Type</label>
          <select value={form.disruptionType} onChange={(e) => setForm({ ...form, disruptionType: e.target.value })} className="w-full px-3 py-2 border rounded-md text-sm">
            <option value="FACULTY_LEAVE">Sudden Faculty Leave</option>
            <option value="ROOM_UNAVAILABLE">Room / Lab Outage</option>
            <option value="SPECIAL_EVENT">Special Campus Event</option>
          </select>
        </div>

        {form.disruptionType === 'FACULTY_LEAVE' ? (
          <div>
            <label className="block text-xs font-medium text-slate-600 mb-1">Affected Faculty</label>
            <select value={form.affectedFacultyId} onChange={(e) => setForm({ ...form, affectedFacultyId: e.target.value })} className="w-full px-3 py-2 border rounded-md text-sm">
              {faculty.map((f) => <option key={f.id} value={f.id}>{f.user?.fullName} ({f.department?.code})</option>)}
            </select>
          </div>
        ) : (
          <div>
            <label className="block text-xs font-medium text-slate-600 mb-1">Affected Room / Lab</label>
            <select value={form.affectedRoomId} onChange={(e) => setForm({ ...form, affectedRoomId: e.target.value })} className="w-full px-3 py-2 border rounded-md text-sm">
              {rooms.map((r) => <option key={r.id} value={r.id}>{r.roomNumber} ({r.roomType})</option>)}
            </select>
          </div>
        )}

        <div>
          <label className="block text-xs font-medium text-slate-600 mb-1">Day Filter (Optional)</label>
          <select value={form.affectedDayOfWeek} onChange={(e) => setForm({ ...form, affectedDayOfWeek: e.target.value })} className="w-full px-3 py-2 border rounded-md text-sm">
            <option value="">All Week Days</option>
            <option value="1">Monday</option><option value="2">Tuesday</option><option value="3">Wednesday</option>
            <option value="4">Thursday</option><option value="5">Friday</option><option value="6">Saturday</option>
          </select>
        </div>

        <div>
          <label className="block text-xs font-medium text-slate-600 mb-1">Reason</label>
          <input value={form.reason} onChange={(e) => setForm({ ...form, reason: e.target.value })} className="w-full px-3 py-2 border rounded-md text-sm" />
        </div>

        <div className="flex items-end">
          <button type="submit" disabled={loading || !selectedTtId} className="w-full inline-flex items-center justify-center gap-2 px-4 py-2 bg-blue-600 hover:bg-blue-700 text-white rounded-md text-sm font-medium disabled:opacity-50">
            <Zap className="w-4 h-4" />
            {loading ? 'Analyzing...' : 'Recommend'}
          </button>
        </div>
      </form>

      {result && (
        <div className="space-y-4">
          <div className="bg-slate-900 text-white rounded-lg p-4 flex flex-wrap items-center justify-between gap-3 text-sm">
            <div className="flex items-center gap-3">
              <Clock className="w-5 h-5 text-emerald-400" />
              <span>Engine Response Time: <strong className="text-emerald-300">{result.response_time_ms} ms</strong></span>
              <span className={`px-2 py-0.5 rounded text-xs font-semibold ${result.sla_under_10s_met ? 'bg-emerald-600 text-white' : 'bg-red-600 text-white'}`}>
                {result.sla_under_10s_met ? 'SLA MET (< 10s)' : 'SLA EXCEEDED'}
              </span>
            </div>
            <div>Affected Classes: <strong>{result.affected_count}</strong></div>
          </div>

          {result.recommendations?.length === 0 ? (
            <div className="bg-white border rounded-lg p-5 text-sm text-slate-500">No scheduled classes are affected by this disruption filter.</div>
          ) : (
            result.recommendations.map((aff, idx) => (
              <div key={idx} className="bg-white border border-slate-200 rounded-lg overflow-hidden">
                <div className="px-5 py-3 bg-slate-50 border-b flex flex-wrap items-center justify-between gap-2 text-sm">
                  <div>
                    <span className="font-bold text-blue-700">{aff.course_code}</span> · Section <strong>{aff.section_name}</strong> · {aff.current_slot_label}
                  </div>
                  <div className="text-xs text-slate-600">
                    Current: {aff.current_faculty_name} | Room {aff.current_room_number}
                  </div>
                </div>
                <div className="divide-y">
                  {aff.candidates.length === 0 ? (
                    <div className="p-4 text-xs text-red-600">No clash-free substitute or alternate room available for this slot.</div>
                  ) : (
                    aff.candidates.map((c, ci) => (
                      <div key={ci} className="px-5 py-3 flex flex-wrap items-center justify-between gap-3 text-xs">
                        <div>
                          <span className="px-2 py-0.5 rounded bg-blue-100 text-blue-800 font-semibold mr-2">{c.strategy}</span>
                          <strong className="text-slate-900">
                            {c.strategy === 'SUBSTITUTE_FACULTY' ? `Substitute: ${c.substitute_faculty_name}` :
                             c.strategy === 'ALTERNATE_ROOM' ? `Alternate Room: ${c.alternate_room_number}` :
                             `Move to Room ${c.alternate_room_number}`}
                          </strong>
                          <span className="text-slate-500 ml-2">({c.explanation})</span>
                        </div>
                        <div className="flex items-center gap-3">
                          <span className="font-semibold text-emerald-700">Score: {c.score}/100</span>
                          <button
                            onClick={() => handleApply(aff, c)}
                            className="inline-flex items-center gap-1 px-3 py-1.5 bg-emerald-600 hover:bg-emerald-700 text-white rounded text-xs font-medium"
                          >
                            <CheckCircle2 className="w-3.5 h-3.5" />
                            Apply Live
                          </button>
                        </div>
                      </div>
                    ))
                  )}
                </div>
              </div>
            ))
          )}
        </div>
      )}

      <div className="bg-white border border-slate-200 rounded-lg overflow-hidden">
        <div className="px-5 py-3.5 border-b font-semibold text-slate-900 text-sm flex items-center gap-2">
          <RefreshCw className="w-4 h-4 text-blue-600" />
          Dynamic Reallocation Audit Log
        </div>
        <table className="w-full text-xs text-left">
          <thead className="bg-slate-50 border-b uppercase text-slate-500">
            <tr><th className="p-3">Disruption</th><th className="p-3">Strategy</th><th className="p-3">Faculty Change</th><th className="p-3">Room Change</th><th className="p-3">Latency</th><th className="p-3">Status</th></tr>
          </thead>
          <tbody className="divide-y">
            {history.length === 0 ? (
              <tr><td colSpan={6} className="p-4 text-slate-500">No dynamic reallocations applied yet.</td></tr>
            ) : history.map((h) => (
              <tr key={h.id}>
                <td className="p-3 font-medium">{h.disruptionType}</td>
                <td className="p-3">{h.strategyApplied}</td>
                <td className="p-3">{h.originalFaculty?.user?.fullName} → <strong>{h.substituteFaculty?.user?.fullName}</strong></td>
                <td className="p-3">{h.originalRoom?.roomNumber} → <strong>{h.alternateRoom?.roomNumber}</strong></td>
                <td className="p-3 text-emerald-700 font-semibold">{h.responseTimeMs} ms</td>
                <td className="p-3"><span className="px-2 py-0.5 rounded bg-emerald-100 text-emerald-800">{h.status}</span></td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
}
