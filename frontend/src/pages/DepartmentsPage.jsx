import React, { useEffect, useState } from 'react';
import api from '../api/client';

export default function DepartmentsPage() {
  const [items, setItems] = useState([]);
  const [form, setForm] = useState({ code: '', name: '', description: '' });

  const load = () => api.get('/departments').then((r) => setItems(r.data));
  useEffect(() => { load(); }, []);

  const handleCreate = async (e) => {
    e.preventDefault();
    await api.post('/departments', form);
    setForm({ code: '', name: '', description: '' });
    load();
  };

  const handleDelete = async (id) => {
    await api.delete(`/departments/${id}`);
    load();
  };

  return (
    <div className="space-y-6">
      <h2 className="text-2xl font-bold text-slate-900">Department Management</h2>

      <form onSubmit={handleCreate} className="bg-white border border-slate-200 rounded-lg p-5 grid grid-cols-1 md:grid-cols-4 gap-3">
        <input placeholder="Code (e.g. MECH)" required value={form.code} onChange={(e) => setForm({ ...form, code: e.target.value })} className="px-3 py-2 border rounded-md text-sm" />
        <input placeholder="Department Name" required value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} className="px-3 py-2 border rounded-md text-sm" />
        <input placeholder="Description" value={form.description} onChange={(e) => setForm({ ...form, description: e.target.value })} className="px-3 py-2 border rounded-md text-sm" />
        <button className="px-4 py-2 bg-blue-600 hover:bg-blue-700 text-white rounded-md text-sm font-medium">Add Department</button>
      </form>

      <div className="bg-white border border-slate-200 rounded-lg overflow-hidden">
        <table className="w-full text-sm text-left">
          <thead className="bg-slate-50 border-b text-xs uppercase text-slate-500">
            <tr><th className="p-3">Code</th><th className="p-3">Name</th><th className="p-3">Description</th><th className="p-3 text-right">Actions</th></tr>
          </thead>
          <tbody className="divide-y">
            {items.map((d) => (
              <tr key={d.id}>
                <td className="p-3 font-semibold text-blue-700">{d.code}</td>
                <td className="p-3 font-medium">{d.name}</td>
                <td className="p-3 text-slate-500">{d.description}</td>
                <td className="p-3 text-right">
                  <button onClick={() => handleDelete(d.id)} className="text-xs text-red-600 hover:underline">Delete</button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
}
