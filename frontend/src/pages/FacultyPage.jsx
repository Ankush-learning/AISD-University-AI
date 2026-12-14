import React, { useEffect, useState } from 'react';
import api from '../api/client';

export default function FacultyPage() {
  const [faculty, setFaculty] = useState([]);
  const [departments, setDepartments] = useState([]);
  const [form, setForm] = useState({ fullName: '', email: '', employeeCode: '', designation: 'Assistant Professor', departmentId: 1, maxWeeklyHours: 18, maxConsecutiveHours: 3 });

  const load = () => {
    api.get('/faculty').then((r) => setFaculty(r.data));
    api.get('/departments').then((r) => setDepartments(r.data));
  };
  useEffect(() => { load(); }, []);

  const handleCreate = async (e) => {
    e.preventDefault();
    await api.post('/faculty', form);
    setForm({ ...form, fullName: '', email: '', employeeCode: '' });
    load();
  };

  return (
    <div className="space-y-6">
      <h2 className="text-2xl font-bold text-slate-900">Faculty Management</h2>

      <form onSubmit={handleCreate} className="bg-white border border-slate-200 rounded-lg p-5 grid grid-cols-1 md:grid-cols-3 gap-3">
        <input placeholder="Full Name" required value={form.fullName} onChange={(e) => setForm({ ...form, fullName: e.target.value })} className="px-3 py-2 border rounded-md text-sm" />
        <input placeholder="Email" type="email" required value={form.email} onChange={(e) => setForm({ ...form, email: e.target.value })} className="px-3 py-2 border rounded-md text-sm" />
        <input placeholder="Employee Code" required value={form.employeeCode} onChange={(e) => setForm({ ...form, employeeCode: e.target.value })} className="px-3 py-2 border rounded-md text-sm" />
        <select value={form.departmentId} onChange={(e) => setForm({ ...form, departmentId: Number(e.target.value) })} className="px-3 py-2 border rounded-md text-sm">
          {departments.map((d) => <option key={d.id} value={d.id}>{d.name}</option>)}
        </select>
        <input placeholder="Designation" value={form.designation} onChange={(e) => setForm({ ...form, designation: e.target.value })} className="px-3 py-2 border rounded-md text-sm" />
        <button className="px-4 py-2 bg-blue-600 hover:bg-blue-700 text-white rounded-md text-sm font-medium">Add Faculty</button>
      </form>

      <div className="bg-white border border-slate-200 rounded-lg overflow-hidden">
        <table className="w-full text-sm text-left">
          <thead className="bg-slate-50 border-b text-xs uppercase text-slate-500">
            <tr><th className="p-3">Code</th><th className="p-3">Name</th><th className="p-3">Department</th><th className="p-3">Designation</th><th className="p-3">Max Hrs/Wk</th><th className="p-3">Max Consec</th></tr>
          </thead>
          <tbody className="divide-y">
            {faculty.map((f) => (
              <tr key={f.id}>
                <td className="p-3 font-mono text-xs">{f.employeeCode}</td>
                <td className="p-3 font-medium">{f.user?.fullName}</td>
                <td className="p-3">{f.department?.code}</td>
                <td className="p-3 text-slate-600">{f.designation}</td>
                <td className="p-3">{f.maxWeeklyHours}h</td>
                <td className="p-3">{f.maxConsecutiveHours}h</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
}
