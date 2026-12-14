import React, { useEffect, useState } from 'react';
import api from '../api/client';
import { useAuth } from '../context/AuthContext';
import TimetableGrid from '../components/TimetableGrid';

export default function StudentTimetablePage() {
  const { user } = useAuth();
  const [entries, setEntries] = useState([]);
  const [timeSlots, setTimeSlots] = useState([]);
  const [day, setDay] = useState('');

  useEffect(() => {
    api.get('/time-slots').then((r) => setTimeSlots(r.data));
    api.get('/timetables').then(async (r) => {
      const latest = r.data.find((t) => t.status === 'PUBLISHED') || r.data[0];
      if (latest) {
        const detail = await api.get(`/timetables/${latest.id}`);
        const filtered = user?.sectionId
          ? detail.data.entries.filter((e) => e.sectionId === user.sectionId)
          : detail.data.entries;
        setEntries(filtered);
      }
    });
  }, [user]);

  return (
    <div className="space-y-5">
      <div className="no-print flex items-center justify-between">
        <h2 className="text-2xl font-bold text-slate-900">My Class Timetable</h2>
        <select value={day} onChange={(e) => setDay(e.target.value)} className="px-3 py-2 border rounded-md text-sm bg-white">
          <option value="">All Days (Mon–Sat)</option>
          <option value="1">Monday</option><option value="2">Tuesday</option><option value="3">Wednesday</option>
          <option value="4">Thursday</option><option value="5">Friday</option><option value="6">Saturday</option>
        </select>
      </div>
      <TimetableGrid entries={entries} timeSlots={timeSlots} selectedDay={day} title={`Class Schedule — ${user?.fullName}`} />
    </div>
  );
}
