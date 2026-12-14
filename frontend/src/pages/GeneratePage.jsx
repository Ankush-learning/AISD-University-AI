import React, { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import api from '../api/client';
import { Cpu, CheckCircle2, AlertCircle } from 'lucide-react';

export default function GeneratePage() {
  const navigate = useNavigate();
  const [departments, setDepartments] = useState([]);
  const [semesters, setSemesters] = useState([]);
  const [form, setForm] = useState({ departmentId: 1, semesterId: 2, name: '', timeLimitSeconds: 30 });
  const [loading, setLoading] = useState(false);
  const [result, setResult] = useState(null);
  const [error, setError] = useState(null);

  useEffect(() => {
    api.get('/departments').then((r) => setDepartments(r.data));
    api.get('/semesters').then((r) => setSemesters(r.data));
  }, []);

  const handleGenerate = async (e) => {
    e.preventDefault();
    setLoading(true);
    setError(null);
    setResult(null);
    try {
      const { data } = await api.post('/timetables/generate', form);
      setResult(data);
    } catch (err) {
      setError(err.response?.data || { message: 'Generation failed' });
    } finally {
      setLoading(false);
    }
  };

  return (
    <div className="space-y-6 max-w-3xl">
      <div>
        <h2 className="text-2xl font-bold text-slate-900">Automatic Timetable Generation</h2>
        <p className="text-sm text-slate-500">Invoke the Google OR-Tools CP-SAT constraint solver to compute a conflict-free, optimized schedule.</p>
      </div>

      <form onSubmit={handleGenerate} className="bg-white border border-slate-200 rounded-lg p-6 space-y-4">
        <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
          <div>
            <label className="block text-xs font-medium text-slate-700 mb-1">Department</label>
            <select value={form.departmentId} onChange={(e) => setForm({ ...form, departmentId: Number(e.target.value) })} className="w-full px-3 py-2 border rounded-md text-sm">
              {departments.map((d) => <option key={d.id} value={d.id}>{d.code} — {d.name}</option>)}
            </select>
          </div>
          <div>
            <label className="block text-xs font-medium text-slate-700 mb-1">Semester</label>
            <select value={form.semesterId} onChange={(e) => setForm({ ...form, semesterId: Number(e.target.value) })} className="w-full px-3 py-2 border rounded-md text-sm">
              {semesters.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}
            </select>
          </div>
        </div>

        <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
          <div>
            <label className="block text-xs font-medium text-slate-700 mb-1">Timetable Name (Optional)</label>
            <input placeholder="e.g. CSE Fall 2026 Draft 1" value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} className="w-full px-3 py-2 border rounded-md text-sm" />
          </div>
          <div>
            <label className="block text-xs font-medium text-slate-700 mb-1">Solver Time Limit (Seconds)</label>
            <input type="number" min={5} max={120} value={form.timeLimitSeconds} onChange={(e) => setForm({ ...form, timeLimitSeconds: Number(e.target.value) })} className="w-full px-3 py-2 border rounded-md text-sm" />
          </div>
        </div>

        <button
          type="submit"
          disabled={loading}
          className="inline-flex items-center gap-2 px-5 py-2.5 bg-blue-600 hover:bg-blue-700 text-white rounded-md text-sm font-medium disabled:opacity-50"
        >
          <Cpu className="w-4 h-4" />
          {loading ? 'Solving Constraints with OR-Tools CP-SAT...' : 'Run Optimization Engine'}
        </button>
      </form>

      {error && (
        <div className="bg-red-50 border border-red-200 rounded-lg p-5 text-sm text-red-800 space-y-2">
          <div className="flex items-center gap-2 font-semibold">
            <AlertCircle className="w-4 h-4" />
            {error.message}
          </div>
          {error.details?.unscheduledSessions?.length > 0 && (
            <ul className="list-disc pl-5 text-xs space-y-1">
              {error.details.unscheduledSessions.map((u, idx) => (
                <li key={idx}><strong>{u.course_code}:</strong> {u.reason}</li>
              ))}
            </ul>
          )}
        </div>
      )}

      {result && (
        <div className="bg-emerald-50 border border-emerald-200 rounded-lg p-6 space-y-3">
          <div className="flex items-center gap-2 text-emerald-900 font-semibold">
            <CheckCircle2 className="w-5 h-5 text-emerald-600" />
            Timetable Generated Successfully ({result.solverStatus})
          </div>
          <div className="grid grid-cols-2 sm:grid-cols-4 gap-3 text-xs">
            <div className="bg-white p-3 rounded border">
              <div className="text-slate-500">Conflicts</div>
              <div className="text-lg font-bold text-emerald-700">{result.conflictCount}</div>
            </div>
            <div className="bg-white p-3 rounded border">
              <div className="text-slate-500">Objective Penalty</div>
              <div className="text-lg font-bold text-slate-900">{result.objectiveScore}</div>
            </div>
            <div className="bg-white p-3 rounded border">
              <div className="text-slate-500">Active Room Util</div>
              <div className="text-lg font-bold text-blue-700">{result.activeRoomUtilizationPct ?? result.roomUtilizationPct}%</div>
            </div>
            <div className="bg-white p-3 rounded border">
              <div className="text-slate-500">Faculty Pref Sat</div>
              <div className="text-lg font-bold text-emerald-700">{result.facultyPreferenceSatisfactionPct ?? 100}%</div>
            </div>
          </div>
          <button
            onClick={() => navigate(`/timetables?id=${result.id}`)}
            className="px-4 py-2 bg-navy-900 text-white rounded-md text-xs font-medium"
          >
            Open in Timetable Viewer →
          </button>
        </div>
      )}
    </div>
  );
}
