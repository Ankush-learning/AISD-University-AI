import React, { useEffect, useState } from 'react';
import api from '../api/client';
import { useAuth } from '../context/AuthContext';
import TimetableGrid from '../components/TimetableGrid';

export default function FacultyTimetablePage() {
  const { user } = useAuth();
  const [entries, setEntries] = useState([]);
  const [timeSlots, setTimeSlots] = useState([]);

  useEffect(() => {
    api.get('/time-slots').then((r) => setTimeSlots(r.data));
    api.get('/timetables').then(async (r) => {
      const latest = r.data.find((t) => t.status === 'PUBLISHED') || r.data[0];
      if (latest) {
        const detail = await api.get(`/timetables/${latest.id}`);
        setEntries(detail.data.entries.filter((e) => e.facultyId === user?.facultyId));
      }
    });
  }, [user]);

  return (
    <div className="space-y-6">
      <h2 className="text-2xl font-bold text-slate-900">My Teaching Schedule</h2>
      <TimetableGrid entries={entries} timeSlots={timeSlots} title={`Personal Timetable — ${user?.fullName}`} />
    </div>
  );
}
