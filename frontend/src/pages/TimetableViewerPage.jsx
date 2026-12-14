import React, { useEffect, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import api from '../api/client';
import { useAuth } from '../context/AuthContext';
import TimetableGrid from '../components/TimetableGrid';

export default function TimetableViewerPage() {
  const { user } = useAuth();
  const [searchParams] = useSearchParams();
  const [timetables, setTimetables] = useState([]);
  const [selectedId, setSelectedId] = useState(searchParams.get('id') || '');
  const [detail, setDetail] = useState(null);
  const [timeSlots, setTimeSlots] = useState([]);
  const [filters, setFilters] = useState({ section: '', faculty: '', room: '', day: '' });
  const [comment, setComment] = useState('');
  const [statusMsg, setStatusMsg] = useState('');

  const loadList = () => {
    api.get('/timetables').then((r) => {
      setTimetables(r.data);
      if (!selectedId && r.data.length > 0) setSelectedId(String(r.data[0].id));
    });
  };

  useEffect(() => {
    loadList();
    api.get('/time-slots').then((r) => setTimeSlots(r.data));
  }, []);

  const loadDetail = (id) => {
    if (!id) return;
    api.get(`/timetables/${id}`).then((r) => setDetail(r.data));
  };

  useEffect(() => { loadDetail(selectedId); }, [selectedId]);

  const handleReview = async (action) => {
    await api.post(`/timetables/${selectedId}/review`, { action, comments: comment });
    setStatusMsg(`Timetable marked as ${action}D.`);
    loadList();
    loadDetail(selectedId);
  };

  const handlePublish = async () => {
    await api.post(`/timetables/${selectedId}/publish`);
    setStatusMsg('Timetable published to Faculty and Students.');
    loadList();
    loadDetail(selectedId);
  };

  const handleRegenerate = async () => {
    setStatusMsg('Regenerating with OR-Tools...');
    await api.post(`/timetables/${selectedId}/regenerate`, { timeLimitSeconds: 30 });
    setStatusMsg('Timetable regenerated successfully.');
    loadList();
    loadDetail(selectedId);
  };

  const entries = (detail?.entries || []).filter((e) => {
    if (filters.section && e.sectionName !== filters.section) return false;
    if (filters.faculty && e.facultyName !== filters.faculty) return false;
    if (filters.room && e.roomNumber !== filters.room) return false;
    return true;
  });

  const uniqueSections = [...new Set((detail?.entries || []).map((e) => e.sectionName))];
  const uniqueFaculty = [...new Set((detail?.entries || []).map((e) => e.facultyName))];
  const uniqueRooms = [...new Set((detail?.entries || []).map((e) => e.roomNumber))];

  return (
    <div className="space-y-5">
      <div className="no-print flex flex-wrap items-center justify-between gap-4">
        <div>
          <h2 className="text-2xl font-bold text-slate-900">Timetable Visualization</h2>
          <p className="text-sm text-slate-500">Filter by section, faculty, room, or day and export to PDF.</p>
        </div>
        <select
          value={selectedId}
          onChange={(e) => setSelectedId(e.target.value)}
          className="px-3 py-2 border border-slate-300 rounded-md text-sm bg-white min-w-[260px]"
        >
          {timetables.map((t) => (
            <option key={t.id} value={t.id}>#{t.id} — {t.name} ({t.status})</option>
          ))}
        </select>
      </div>

      {statusMsg && <div className="no-print p-3 bg-blue-50 border border-blue-200 text-blue-800 text-sm rounded-md">{statusMsg}</div>}

      {detail && (
        <>
          <div className="no-print bg-white border border-slate-200 rounded-lg p-4 flex flex-wrap items-center justify-between gap-3">
            <div className="flex flex-wrap items-center gap-2 text-xs">
              <select value={filters.section} onChange={(e) => setFilters({ ...filters, section: e.target.value })} className="px-2.5 py-1.5 border rounded-md">
                <option value="">All Sections</option>
                {uniqueSections.map((s) => <option key={s} value={s}>{s}</option>)}
              </select>
              <select value={filters.faculty} onChange={(e) => setFilters({ ...filters, faculty: e.target.value })} className="px-2.5 py-1.5 border rounded-md">
                <option value="">All Faculty</option>
                {uniqueFaculty.map((f) => <option key={f} value={f}>{f}</option>)}
              </select>
              <select value={filters.room} onChange={(e) => setFilters({ ...filters, room: e.target.value })} className="px-2.5 py-1.5 border rounded-md">
                <option value="">All Rooms</option>
                {uniqueRooms.map((r) => <option key={r} value={r}>{r}</option>)}
              </select>
              <select value={filters.day} onChange={(e) => setFilters({ ...filters, day: e.target.value })} className="px-2.5 py-1.5 border rounded-md">
                <option value="">Mon – Sat</option>
                <option value="1">Monday</option><option value="2">Tuesday</option><option value="3">Wednesday</option>
                <option value="4">Thursday</option><option value="5">Friday</option><option value="6">Saturday</option>
              </select>
            </div>

            <div className="flex flex-wrap items-center gap-2">
              {(user?.role === 'HOD' || user?.role === 'ADMIN') && (
                <>
                  <input placeholder="Review comment..." value={comment} onChange={(e) => setComment(e.target.value)} className="px-2.5 py-1.5 border rounded-md text-xs" />
                  <button onClick={() => handleReview('APPROVE')} className="px-3 py-1.5 bg-emerald-600 text-white rounded text-xs font-medium">Approve</button>
                  <button onClick={() => handleReview('REJECT')} className="px-3 py-1.5 bg-red-600 text-white rounded text-xs font-medium">Reject</button>
                  <button onClick={handleRegenerate} className="px-3 py-1.5 bg-slate-700 text-white rounded text-xs font-medium">Regenerate</button>
                </>
              )}
              {user?.role === 'ADMIN' && (
                <button onClick={handlePublish} className="px-3 py-1.5 bg-blue-600 text-white rounded text-xs font-medium">Publish</button>
              )}
            </div>
          </div>

          <TimetableGrid
            entries={entries}
            timeSlots={timeSlots}
            selectedDay={filters.day}
            title={`${detail.name} · Status: ${detail.status} · Conflicts: ${detail.conflictCount}`}
          />
        </>
      )}
    </div>
  );
}
