import React, { useEffect, useState } from 'react';
import api from '../api/client';
import { CheckCircle2, AlertTriangle } from 'lucide-react';

export default function ConflictsPage() {
  const [timetables, setTimetables] = useState([]);
  const [selectedId, setSelectedId] = useState('');
  const [conflicts, setConflicts] = useState([]);
  const [reportText, setReportText] = useState('');
  const [reportMsg, setReportMsg] = useState('');

  useEffect(() => {
    api.get('/timetables').then((r) => {
      setTimetables(r.data);
      if (r.data.length > 0) setSelectedId(String(r.data[0].id));
    });
  }, []);

  useEffect(() => {
    if (selectedId) {
      api.get(`/timetables/${selectedId}/conflicts`).then((r) => setConflicts(r.data));
    }
  }, [selectedId]);

  const submitReport = async (e) => {
    e.preventDefault();
    await api.post('/timetables/report-conflict', { timetableId: Number(selectedId), message: reportText });
    setReportText('');
    setReportMsg('Conflict report sent to Admin.');
  };

  return (
    <div className="space-y-6 max-w-4xl">
      <div className="flex items-center justify-between gap-4">
        <h2 className="text-2xl font-bold text-slate-900">Conflict Detection Dashboard</h2>
        <select value={selectedId} onChange={(e) => setSelectedId(e.target.value)} className="px-3 py-2 border rounded-md text-sm bg-white">
          {timetables.map((t) => <option key={t.id} value={t.id}>#{t.id} — {t.name}</option>)}
        </select>
      </div>

      {conflicts.length === 0 ? (
        <div className="bg-emerald-50 border border-emerald-200 rounded-lg p-6 flex items-center gap-3 text-emerald-900">
          <CheckCircle2 className="w-6 h-6 text-emerald-600" />
          <div>
            <div className="font-semibold">Zero Hard Conflicts Detected</div>
            <div className="text-xs text-emerald-700">Independent validator verified every occupied slot across faculty, rooms, sections, capacities, and breaks.</div>
          </div>
        </div>
      ) : (
        <div className="bg-red-50 border border-red-200 rounded-lg p-5 space-y-2">
          <div className="flex items-center gap-2 font-semibold text-red-900">
            <AlertTriangle className="w-5 h-5" />
            {conflicts.length} Conflict(s) Found
          </div>
          {conflicts.map((c, i) => (
            <div key={i} className="bg-white p-3 rounded border border-red-200 text-sm">
              <span className="font-semibold text-red-700">[{c.conflict_type}]</span> {c.message}
            </div>
          ))}
        </div>
      )}

      <form onSubmit={submitReport} className="bg-white border border-slate-200 rounded-lg p-5 space-y-3">
        <h3 className="font-semibold text-slate-900 text-sm">Report a Scheduling Issue</h3>
        {reportMsg && <div className="text-xs text-emerald-700">{reportMsg}</div>}
        <textarea
          rows={3}
          required
          placeholder="Describe any room equipment issue, faculty timing conflict, or requested change..."
          value={reportText}
          onChange={(e) => setReportText(e.target.value)}
          className="w-full px-3 py-2 border rounded-md text-sm"
        />
        <button className="px-4 py-2 bg-navy-900 text-white rounded-md text-xs font-medium">Submit Conflict Report</button>
      </form>
    </div>
  );
}
