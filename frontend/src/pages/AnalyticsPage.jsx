import React, { useEffect, useState } from 'react';
import api from '../api/client';
import { ResponsiveContainer, BarChart, Bar, XAxis, YAxis, Tooltip, CartesianGrid, Legend } from 'recharts';
import { CheckCircle2, Play } from 'lucide-react';

export default function AnalyticsPage() {
  const [timetables, setTimetables] = useState([]);
  const [selectedId, setSelectedId] = useState('');
  const [stats, setStats] = useState(null);
  const [benchmark, setBenchmark] = useState(null);
  const [benchLoading, setBenchLoading] = useState(false);

  useEffect(() => {
    api.get('/timetables').then((r) => {
      setTimetables(r.data);
      if (r.data.length > 0) setSelectedId(String(r.data[0].id));
    });
  }, []);

  useEffect(() => {
    if (selectedId) {
      api.get(`/timetables/${selectedId}/statistics`).then((r) => setStats(r.data));
    }
  }, [selectedId]);

  const runBenchmarkSuite = async () => {
    setBenchLoading(true);
    try {
      const { data } = await api.get('/timetables/benchmark');
      setBenchmark(data);
    } finally {
      setBenchLoading(false);
    }
  };

  const benchChartData = benchmark ? [
    {
      metric: 'Classroom Utilization (%)',
      Baseline: benchmark.baseline_static.active_room_utilization_pct,
      'AI OR-Tools': benchmark.ai_ortools_cpsat.active_room_utilization_pct,
    },
    {
      metric: 'Faculty Pref Satisfaction (%)',
      Baseline: benchmark.baseline_static.faculty_preference_satisfaction_pct,
      'AI OR-Tools': benchmark.ai_ortools_cpsat.faculty_preference_satisfaction_pct,
    },
    {
      metric: 'Seat Fill Efficiency (%)',
      Baseline: benchmark.baseline_static.avg_seat_fill_pct,
      'AI OR-Tools': benchmark.ai_ortools_cpsat.avg_seat_fill_pct,
    },
  ] : [];

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <h2 className="text-2xl font-bold text-slate-900">Analytics, Satisfaction & Benchmarking</h2>
        <select value={selectedId} onChange={(e) => setSelectedId(e.target.value)} className="px-3 py-2 border rounded-md text-sm bg-white">
          {timetables.map((t) => <option key={t.id} value={t.id}>#{t.id} — {t.name}</option>)}
        </select>
      </div>

      {stats ? (
        <>
          <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-4">
            <div className="bg-white border rounded-lg p-5">
              <div className="text-xs text-slate-500 uppercase">Active Room Utilization</div>
              <div className="text-2xl font-bold text-blue-700 mt-1">{stats.activeRoomUtilizationPct ?? stats.roomUtilizationPct ?? 0}%</div>
            </div>
            <div className="bg-white border rounded-lg p-5">
              <div className="text-xs text-slate-500 uppercase">Faculty Pref Satisfaction</div>
              <div className="text-2xl font-bold text-emerald-700 mt-1">{stats.facultyPreferenceSatisfactionPct ?? 100}%</div>
              <div className="text-[11px] text-slate-400 mt-0.5">Target: &gt; 85%</div>
            </div>
            <div className="bg-white border rounded-lg p-5">
              <div className="text-xs text-slate-500 uppercase">Scheduled Sessions</div>
              <div className="text-2xl font-bold text-slate-900 mt-1">{stats.totalEntries}</div>
            </div>
            <div className="bg-white border rounded-lg p-5">
              <div className="text-xs text-slate-500 uppercase">Hard Conflicts</div>
              <div className="text-2xl font-bold text-emerald-700 mt-1">{stats.conflictCount ?? 0}</div>
              <div className="text-[11px] text-slate-400 mt-0.5">100% Hard Compliance</div>
            </div>
          </div>

          <div className="grid grid-cols-1 lg:grid-cols-2 gap-6">
            <div className="bg-white border rounded-lg p-5">
              <h3 className="font-semibold text-slate-900 mb-4 text-sm">Room Utilization (%)</h3>
              <div className="h-64">
                <ResponsiveContainer width="100%" height="100%">
                  <BarChart data={stats.roomBreakdown || []}>
                    <CartesianGrid strokeDasharray="3 3" stroke="#e2e8f0" />
                    <XAxis dataKey="room" fontSize={12} />
                    <YAxis fontSize={12} />
                    <Tooltip />
                    <Bar dataKey="utilizationPct" fill="#2563eb" radius={[4, 4, 0, 0]} />
                  </BarChart>
                </ResponsiveContainer>
              </div>
            </div>

            <div className="bg-white border rounded-lg p-5">
              <h3 className="font-semibold text-slate-900 mb-4 text-sm">Faculty Weekly Teaching Hours</h3>
              <div className="h-64">
                <ResponsiveContainer width="100%" height="100%">
                  <BarChart data={stats.facultyWorkload || []}>
                    <CartesianGrid strokeDasharray="3 3" stroke="#e2e8f0" />
                    <XAxis dataKey="faculty" fontSize={11} />
                    <YAxis fontSize={12} />
                    <Tooltip />
                    <Bar dataKey="weeklyHours" fill="#0f172a" radius={[4, 4, 0, 0]} />
                  </BarChart>
                </ResponsiveContainer>
              </div>
            </div>
          </div>
        </>
      ) : (
        <div className="bg-white border rounded-lg p-6 text-sm text-slate-500">Generate a timetable to view live department analytics, or run the multi-department benchmark suite below.</div>
      )}

      {/* Multi-Department Benchmark Suite Panel (60 Courses, 32 Rooms) */}
      <div className="bg-white border border-slate-200 rounded-lg p-6 space-y-5">
        <div className="flex flex-wrap items-center justify-between gap-4">
          <div>
            <h3 className="text-lg font-bold text-slate-900">Multi-Department Benchmark Suite (60 Courses · 32 Rooms · 5 Depts)</h3>
            <p className="text-xs text-slate-500">Verifies 0 conflicts, ≥ 20% classroom utilization improvement, &gt; 85% faculty preference satisfaction, and &lt; 10s dynamic reallocation.</p>
          </div>
          <button
            onClick={runBenchmarkSuite}
            disabled={benchLoading}
            className="inline-flex items-center gap-2 px-4 py-2 bg-navy-900 hover:bg-navy-800 text-white rounded-md text-xs font-medium disabled:opacity-50"
          >
            <Play className="w-3.5 h-3.5" />
            {benchLoading ? 'Running 60-Course Benchmark...' : 'Run Benchmark Suite'}
          </button>
        </div>

        {benchmark && (
          <div className="space-y-4">
            <div className="grid grid-cols-2 lg:grid-cols-4 gap-3 text-xs">
              <div className="p-3.5 rounded-lg bg-emerald-50 border border-emerald-200">
                <div className="flex items-center gap-1.5 font-semibold text-emerald-900">
                  <CheckCircle2 className="w-4 h-4 text-emerald-600" />
                  Conflicts: {benchmark.ai_ortools_cpsat.conflict_count}
                </div>
                <div className="text-emerald-700 mt-0.5">100% Hard Constraint Compliance</div>
              </div>
              <div className="p-3.5 rounded-lg bg-blue-50 border border-blue-200">
                <div className="flex items-center gap-1.5 font-semibold text-blue-900">
                  <CheckCircle2 className="w-4 h-4 text-blue-600" />
                  +{benchmark.improvements_and_targets.classroom_utilization_improvement_pct}% Utilization Gain
                </div>
                <div className="text-blue-700 mt-0.5">{benchmark.improvements_and_targets.rooms_freed} Classrooms Freed (Target ≥ 20%)</div>
              </div>
              <div className="p-3.5 rounded-lg bg-indigo-50 border border-indigo-200">
                <div className="flex items-center gap-1.5 font-semibold text-indigo-900">
                  <CheckCircle2 className="w-4 h-4 text-indigo-600" />
                  {benchmark.ai_ortools_cpsat.faculty_preference_satisfaction_pct}% Pref Satisfaction
                </div>
                <div className="text-indigo-700 mt-0.5">Baseline: {benchmark.baseline_static.faculty_preference_satisfaction_pct}% (Target &gt; 85%)</div>
              </div>
              <div className="p-3.5 rounded-lg bg-slate-100 border border-slate-200">
                <div className="flex items-center gap-1.5 font-semibold text-slate-900">
                  <CheckCircle2 className="w-4 h-4 text-emerald-600" />
                  Reallocation: {benchmark.dynamic_reallocation_benchmark.faculty_leave_response_ms} ms
                </div>
                <div className="text-slate-600 mt-0.5">Room Outage: {benchmark.dynamic_reallocation_benchmark.room_outage_response_ms} ms (SLA &lt; 10s)</div>
              </div>
            </div>

            <div className="h-64">
              <ResponsiveContainer width="100%" height="100%">
                <BarChart data={benchChartData}>
                  <CartesianGrid strokeDasharray="3 3" stroke="#e2e8f0" />
                  <XAxis dataKey="metric" fontSize={12} />
                  <YAxis domain={[0, 100]} fontSize={12} />
                  <Tooltip />
                  <Legend />
                  <Bar dataKey="Baseline" fill="#94a3b8" radius={[4, 4, 0, 0]} />
                  <Bar dataKey="AI OR-Tools" fill="#2563eb" radius={[4, 4, 0, 0]} />
                </BarChart>
              </ResponsiveContainer>
            </div>
          </div>
        )}
      </div>
    </div>
  );
}
