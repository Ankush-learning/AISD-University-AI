import React, { useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { useAuth } from '../context/AuthContext';

export default function LoginPage() {
  const { login, register } = useAuth();
  const navigate = useNavigate();
  const [mode, setMode] = useState('login');
  const [form, setForm] = useState({
    email: 'admin@university.edu',
    password: 'password123',
    fullName: '',
    role: 'STUDENT',
    departmentId: 1,
    sectionId: 1,
  });
  const [error, setError] = useState('');
  const [loading, setLoading] = useState(false);

  const handleSubmit = async (e) => {
    e.preventDefault();
    setError('');
    setLoading(true);
    try {
      if (mode === 'login') {
        await login(form.email, form.password);
      } else {
        await register({
          email: form.email,
          password: form.password,
          fullName: form.fullName,
          role: form.role,
          departmentId: Number(form.departmentId),
          sectionId: form.role === 'STUDENT' ? Number(form.sectionId) : null,
        });
      }
      navigate('/');
    } catch (err) {
      setError(err.response?.data?.message || 'Authentication failed');
    } finally {
      setLoading(false);
    }
  };

  const quickFill = (email) => setForm({ ...form, email, password: 'password123' });

  return (
    <div className="min-h-screen flex items-center justify-center bg-slate-100 p-4">
      <div className="w-full max-w-md bg-white border border-slate-200 rounded-xl shadow-sm p-8">
        <div className="mb-6">
          <div className="inline-flex items-center gap-2 text-blue-700 font-semibold text-sm mb-1">
            UniSchedule AI
          </div>
          <h1 className="text-2xl font-bold text-slate-900">
            {mode === 'login' ? 'Sign in to your account' : 'Create an account'}
          </h1>
          <p className="text-sm text-slate-500 mt-1">
            Intelligent University Timetable & Resource Scheduling
          </p>
        </div>

        {error && (
          <div className="mb-4 p-3 rounded-md bg-red-50 border border-red-200 text-red-700 text-sm">
            {error}
          </div>
        )}

        <form onSubmit={handleSubmit} className="space-y-4">
          {mode === 'register' && (
            <div>
              <label className="block text-xs font-medium text-slate-700 mb-1">Full Name</label>
              <input
                type="text"
                required
                value={form.fullName}
                onChange={(e) => setForm({ ...form, fullName: e.target.value })}
                className="w-full px-3 py-2 border border-slate-300 rounded-md text-sm focus:outline-none focus:ring-2 focus:ring-blue-500"
              />
            </div>
          )}

          <div>
            <label className="block text-xs font-medium text-slate-700 mb-1">University Email</label>
            <input
              type="email"
              required
              value={form.email}
              onChange={(e) => setForm({ ...form, email: e.target.value })}
              className="w-full px-3 py-2 border border-slate-300 rounded-md text-sm focus:outline-none focus:ring-2 focus:ring-blue-500"
            />
          </div>

          <div>
            <label className="block text-xs font-medium text-slate-700 mb-1">Password</label>
            <input
              type="password"
              required
              value={form.password}
              onChange={(e) => setForm({ ...form, password: e.target.value })}
              className="w-full px-3 py-2 border border-slate-300 rounded-md text-sm focus:outline-none focus:ring-2 focus:ring-blue-500"
            />
          </div>

          {mode === 'register' && (
            <div className="grid grid-cols-2 gap-3">
              <div>
                <label className="block text-xs font-medium text-slate-700 mb-1">Department ID</label>
                <input
                  type="number"
                  min={1}
                  value={form.departmentId}
                  onChange={(e) => setForm({ ...form, departmentId: e.target.value })}
                  className="w-full px-3 py-2 border border-slate-300 rounded-md text-sm"
                />
              </div>
              <div>
                <label className="block text-xs font-medium text-slate-700 mb-1">Section ID</label>
                <input
                  type="number"
                  min={1}
                  value={form.sectionId}
                  onChange={(e) => setForm({ ...form, sectionId: e.target.value })}
                  className="w-full px-3 py-2 border border-slate-300 rounded-md text-sm"
                />
              </div>
              <p className="col-span-2 text-[11px] text-slate-500">
                Public registration creates a <strong>STUDENT</strong> account. Admin, HOD, and Faculty accounts are provisioned by administrators.
              </p>
            </div>
          )}

          <button
            type="submit"
            disabled={loading}
            className="w-full py-2.5 rounded-md bg-blue-600 hover:bg-blue-700 text-white font-medium text-sm transition-colors disabled:opacity-50"
          >
            {loading ? 'Please wait...' : mode === 'login' ? 'Sign In' : 'Register'}
          </button>
        </form>

        {mode === 'login' && (
          <div className="mt-5 pt-4 border-t border-slate-200">
            <div className="text-xs font-medium text-slate-500 mb-2">Quick Demo Accounts (password: password123)</div>
            <div className="grid grid-cols-2 gap-2">
              <button onClick={() => quickFill('admin@university.edu')} className="px-2 py-1.5 text-xs bg-slate-100 hover:bg-slate-200 rounded text-slate-700">Admin</button>
              <button onClick={() => quickFill('hod.cse@university.edu')} className="px-2 py-1.5 text-xs bg-slate-100 hover:bg-slate-200 rounded text-slate-700">HOD (CSE)</button>
              <button onClick={() => quickFill('f.sharma@university.edu')} className="px-2 py-1.5 text-xs bg-slate-100 hover:bg-slate-200 rounded text-slate-700">Faculty</button>
              <button onClick={() => quickFill('student.cse@university.edu')} className="px-2 py-1.5 text-xs bg-slate-100 hover:bg-slate-200 rounded text-slate-700">Student</button>
            </div>
          </div>
        )}

        <div className="mt-4 text-center text-xs text-slate-500">
          {mode === 'login' ? (
            <>Don't have an account? <button onClick={() => setMode('register')} className="text-blue-600 font-medium hover:underline">Register</button></>
          ) : (
            <>Already have an account? <button onClick={() => setMode('login')} className="text-blue-600 font-medium hover:underline">Sign in</button></>
          )}
        </div>
      </div>
    </div>
  );
}
