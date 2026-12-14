import React from 'react';
import { Link, useLocation, useNavigate } from 'react-router-dom';
import { useAuth } from '../context/AuthContext';
import {
  LayoutDashboard, Building2, Users, BookOpen, Layers, DoorOpen,
  Clock, Sliders, Cpu, CalendarDays, AlertTriangle, BarChart3,
  LogOut, GraduationCap, UserCheck, Zap, Bot
} from 'lucide-react';

const NAV_ITEMS = [
  { to: '/', label: 'Dashboard', icon: LayoutDashboard, roles: ['ADMIN', 'HOD', 'FACULTY', 'STUDENT'] },
  { to: '/agent', label: 'AI Agent Center', icon: Bot, roles: ['ADMIN', 'HOD'] },
  { to: '/departments', label: 'Departments', icon: Building2, roles: ['ADMIN'] },
  { to: '/faculty', label: 'Faculty', icon: Users, roles: ['ADMIN', 'HOD'] },
  { to: '/courses', label: 'Courses & Electives', icon: BookOpen, roles: ['ADMIN'] },
  { to: '/sections', label: 'Sections & Programs', icon: Layers, roles: ['ADMIN'] },
  { to: '/rooms', label: 'Rooms & Labs', icon: DoorOpen, roles: ['ADMIN'] },
  { to: '/availability', label: 'Faculty Availability', icon: Clock, roles: ['ADMIN', 'FACULTY'] },
  { to: '/constraints', label: 'Constraints', icon: Sliders, roles: ['ADMIN'] },
  { to: '/generate', label: 'Generate Timetable', icon: Cpu, roles: ['ADMIN', 'HOD'] },
  { to: '/reallocate', label: 'Dynamic Reallocation', icon: Zap, roles: ['ADMIN', 'HOD'] },
  { to: '/timetables', label: 'Timetable Viewer', icon: CalendarDays, roles: ['ADMIN', 'HOD', 'FACULTY', 'STUDENT'] },
  { to: '/conflicts', label: 'Conflict Center', icon: AlertTriangle, roles: ['ADMIN', 'HOD', 'FACULTY'] },
  { to: '/faculty-timetable', label: 'My Teaching Schedule', icon: UserCheck, roles: ['FACULTY'] },
  { to: '/student-timetable', label: 'My Class Schedule', icon: GraduationCap, roles: ['STUDENT'] },
  { to: '/analytics', label: 'Analytics & Benchmarks', icon: BarChart3, roles: ['ADMIN', 'HOD'] },
];

export default function Layout({ children }) {
  const { user, logout } = useAuth();
  const location = useLocation();
  const navigate = useNavigate();

  const handleLogout = () => {
    logout();
    navigate('/login');
  };

  const allowed = NAV_ITEMS.filter((item) => item.roles.includes(user?.role));

  return (
    <div className="min-h-screen flex bg-slate-50">
      <aside className="no-print w-64 bg-navy-900 text-slate-200 flex flex-col shrink-0">
        <div className="p-5 border-b border-slate-800">
          <div className="flex items-center gap-2.5">
            <div className="w-8 h-8 rounded-lg bg-blue-600 flex items-center justify-center font-bold text-white">
              U
            </div>
            <div>
              <h1 className="font-semibold text-white text-sm tracking-tight">UniSchedule AI</h1>
              <p className="text-[11px] text-slate-400">OR-Tools CP-SAT Engine</p>
            </div>
          </div>
        </div>

        <nav className="flex-1 p-3 space-y-1 overflow-y-auto">
          {allowed.map((item) => {
            const Icon = item.icon;
            const active = location.pathname === item.to;
            return (
              <Link
                key={item.to}
                to={item.to}
                className={`flex items-center gap-3 px-3 py-2 rounded-md text-sm font-medium transition-colors ${
                  active
                    ? 'bg-blue-600 text-white'
                    : 'text-slate-300 hover:bg-navy-800 hover:text-white'
                }`}
              >
                <Icon className="w-4 h-4 shrink-0" />
                <span>{item.label}</span>
              </Link>
            );
          })}
        </nav>

        <div className="p-4 border-t border-slate-800">
          <div className="text-xs text-slate-400 mb-1">{user?.role}</div>
          <div className="text-sm font-medium text-white truncate">{user?.fullName}</div>
          <div className="text-xs text-slate-400 truncate mb-3">{user?.email}</div>
          <button
            onClick={handleLogout}
            className="w-full flex items-center justify-center gap-2 px-3 py-1.5 rounded-md bg-navy-800 hover:bg-slate-700 text-xs font-medium text-slate-200 transition-colors"
          >
            <LogOut className="w-3.5 h-3.5" />
            Sign Out
          </button>
        </div>
      </aside>

      <main className="flex-1 p-6 md:p-8 overflow-x-auto">
        {children}
      </main>
    </div>
  );
}
