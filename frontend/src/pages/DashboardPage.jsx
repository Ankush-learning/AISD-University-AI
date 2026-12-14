import React, { useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import api from '../api/client';
import { useAuth } from '../context/AuthContext';
import { Building2, Users, BookOpen, DoorOpen, CalendarDays, Bell } from 'lucide-react';

export default function DashboardPage() {
  const { user } = useAuth();
  const [stats, setStats] = useState({ departments: 0, faculty: 0, courses: 0, rooms: 0 });
  const [timetables, setTimetables] = useState([]);
  const [notifications, setNotifications] = useState([]);

  useEffect(() => {
    Promise.allSettled([
      api.get('/departments'),
      api.get('/faculty'),
      api.get('/courses'),
      api.get('/rooms'),
      api.get('/timetables'),
      api.get('/notifications'),
    ]).then(([d, f, c, r, t, n]) => {
      setStats({
        departments: d.status === 'fulfilled' ? d.value.data.length : 0,
        faculty: f.status === 'fulfilled' ? f.value.data.length : 0,
        courses: c.status === 'fulfilled' ? c.value.data.length : 0,
        rooms: r.status === 'fulfilled' ? r.value.data.length : 0,
      });
      if (t.status === 'fulfilled') setTimetables(t.value.data.slice(0, 6));
      if (n.status === 'fulfilled') setNotifications(n.value.data.slice(0, 6));
    });
  }, []);

  const cards = [
    { label: 'Departments', value: stats.departments, icon: Building2, color: 'text-blue-600 bg-blue-50' },
    { label: 'Faculty Members', value: stats.faculty, icon: Users, color: 'text-indigo-600 bg-indigo-50' },
    { label: 'Courses', value: stats.courses, icon: BookOpen, color: 'text-emerald-600 bg-emerald-50' },
    { label: 'Rooms & Labs', value: stats.rooms, icon: DoorOpen, color: 'text-amber-600 bg-amber-50' },
  ];

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h2 className="text-2xl font-bold text-slate-900">Welcome back, {user?.fullName}</h2>
          <p className="text-sm text-slate-500">Role: {user?.role} · University Scheduling Control Center</p>
        </div>
        {(user?.role === 'ADMIN' || user?.role === 'HOD') && (
          <Link to="/generate" className="px-4 py-2 rounded-md bg-blue-600 hover:bg-blue-700 text-white text-sm font-medium">
            + Generate Timetable
          </Link>
        )}
      </div>

      <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-4">
        {cards.map((c) => {
          const Icon = c.icon;
          return (
            <div key={c.label} className="bg-white border border-slate-200 rounded-lg p-5 flex items-center justify-between">
              <div>
                <div className="text-xs font-medium text-slate-500 uppercase tracking-wider">{c.label}</div>
                <div className="text-2xl font-bold text-slate-900 mt-1">{c.value}</div>
              </div>
              <div className={`p-3 rounded-lg ${c.color}`}>
                <Icon className="w-5 h-5" />
              </div>
            </div>
          );
        })}
      </div>

      <div className="grid grid-cols-1 lg:grid-cols-3 gap-6">
        <div className="lg:col-span-2 bg-white border border-slate-200 rounded-lg">
          <div className="px-5 py-4 border-b border-slate-200 flex items-center justify-between">
            <div className="flex items-center gap-2 font-semibold text-slate-900">
              <CalendarDays className="w-4 h-4 text-blue-600" />
              Recent Timetables
            </div>
            <Link to="/timetables" className="text-xs text-blue-600 hover:underline">View all</Link>
          </div>
          <div className="divide-y divide-slate-100">
            {timetables.length === 0 ? (
              <div className="p-6 text-sm text-slate-500">No timetables generated yet. Use "Generate Timetable" to run the OR-Tools CP-SAT solver.</div>
            ) : (
              timetables.map((tt) => (
                <div key={tt.id} className="px-5 py-3.5 flex items-center justify-between text-sm">
                  <div>
                    <div className="font-medium text-slate-900">{tt.name}</div>
                    <div className="text-xs text-slate-500">
                      Solver: {tt.solverStatus || 'N/A'} · Conflicts: {tt.conflictCount ?? 0} · Room Util: {tt.roomUtilizationPct ?? 0}%
                    </div>
                  </div>
                  <span className={`px-2.5 py-0.5 rounded-full text-xs font-medium ${
                    tt.status === 'PUBLISHED' ? 'bg-emerald-100 text-emerald-800' :
                    tt.status === 'APPROVED' ? 'bg-blue-100 text-blue-800' :
                    tt.status === 'REJECTED' ? 'bg-red-100 text-red-800' :
                    'bg-amber-100 text-amber-800'
                  }`}>
                    {tt.status}
                  </span>
                </div>
              ))
            )}
          </div>
        </div>

        <div className="bg-white border border-slate-200 rounded-lg">
          <div className="px-5 py-4 border-b border-slate-200 flex items-center gap-2 font-semibold text-slate-900">
            <Bell className="w-4 h-4 text-blue-600" />
            Notifications
          </div>
          <div className="divide-y divide-slate-100">
            {notifications.length === 0 ? (
              <div className="p-6 text-sm text-slate-500">No notifications yet.</div>
            ) : (
              notifications.map((n) => (
                <div key={n.id} className="p-4 text-xs">
                  <div className="font-semibold text-slate-800">{n.title}</div>
                  <div className="text-slate-600 mt-1">{n.message}</div>
                </div>
              ))
            )}
          </div>
        </div>
      </div>
    </div>
  );
}
