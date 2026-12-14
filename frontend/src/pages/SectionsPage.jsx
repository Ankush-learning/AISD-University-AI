import React, { useEffect, useState } from 'react';
import api from '../api/client';

export default function SectionsPage() {
  const [sections, setSections] = useState([]);
  const [programs, setPrograms] = useState([]);
  const [semesters, setSemesters] = useState([]);
  const [form, setForm] = useState({ programId: 1, semesterId: 1, name: '', studentStrength: 55, batchYear: 2026 });

  const load = () => {
    api.get('/sections').then((r) => setSections(r.data));
    api.get('/programs').then((r) => setPrograms(r.data));
    api.get('/semesters').then((r) => setSemesters(r.data));
  };
  useEffect(() => { load(); }, []);

  const handleCreate = async (e) => {
    e.preventDefault();
    await api.post('/sections', form);
    setForm({ ...form, name: '' });
    load();
  };

  return (
    <div className="space-y-6">
      <h2 className="text-2xl font-bold text-slate-900">Sections & Programs</h2>

      <form onSubmit={handleCreate} className="bg-white border border-slate-200 rounded-lg p-5 grid grid-cols-1 md:grid-cols-5 gap-3">
        <select value={form.programId} onChange={(e) => setForm({ ...form, programId: Number(e.target.value) })} className="px-3 py-2 border rounded-md text-sm">
          {programs.map((p) => <option key={p.id} value={p.id}>{p.code}</option>)}
        </select>
        <select value={form.semesterId} onChange={(e) => setForm({ ...form, semesterId: Number(e.target.value) })} className="px-3 py-2 border rounded-md text-sm">
          {semesters.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}
        </select>
        <input placeholder="Section Name (CSE-5A)" required value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} className="px-3 py-2 border rounded-md text-sm" />
        <input type="number" min={1} placeholder="Strength" required value={form.studentStrength} onChange={(e) => setForm({ ...form, studentStrength: Number(e.target.value) })} className="px-3 py-2 border rounded-md text-sm" />
        <button className="px-4 py-2 bg-blue-600 text-white rounded-md text-sm font-medium">Add Section</button>
      </form>

      <div className="bg-white border border-slate-200 rounded-lg overflow-hidden">
        <table className="w-full text-sm text-left">
          <thead className="bg-slate-50 border-b text-xs uppercase text-slate-500">
            <tr><th className="p-3">Section</th><th className="p-3">Program</th><th className="p-3">Semester</th><th className="p-3">Student Strength</th><th className="p-3">Batch</th></tr>
          </thead>
          <tbody className="divide-y">
            {sections.map((s) => (
              <tr key={s.id}>
                <td className="p-3 font-semibold text-blue-700">{s.name}</td>
                <td className="p-3">{s.program?.name}</td>
                <td className="p-3">{s.semester?.name}</td>
                <td className="p-3">{s.studentStrength} students</td>
                <td className="p-3">{s.batchYear}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
}
