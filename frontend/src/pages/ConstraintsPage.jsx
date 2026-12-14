import React, { useEffect, useState } from 'react';
import api from '../api/client';

export default function ConstraintsPage() {
  const [constraints, setConstraints] = useState([]);
  const [msg, setMsg] = useState('');

  const load = () => api.get('/constraints').then((r) => setConstraints(r.data));
  useEffect(() => { load(); }, []);

  const updateItem = async (c, patch) => {
    await api.put(`/constraints/${c.id}`, { ...c, ...patch });
    setMsg(`Updated ${c.name}`);
    setTimeout(() => setMsg(''), 2000);
    load();
  };

  return (
    <div className="space-y-6">
      <div>
        <h2 className="text-2xl font-bold text-slate-900">Scheduling Constraints Configuration</h2>
        <p className="text-sm text-slate-500">Hard constraints are strictly enforced by OR-Tools CP-SAT. Soft constraints optimize schedule quality via penalty weights.</p>
      </div>

      {msg && <div className="p-3 bg-blue-50 border border-blue-200 text-blue-800 text-sm rounded-md">{msg}</div>}

      <div className="bg-white border border-slate-200 rounded-lg overflow-hidden">
        <table className="w-full text-sm text-left">
          <thead className="bg-slate-50 border-b text-xs uppercase text-slate-500">
            <tr><th className="p-3">Type</th><th className="p-3">Constraint</th><th className="p-3">Description</th><th className="p-3 w-32">Weight</th><th className="p-3">Enabled</th></tr>
          </thead>
          <tbody className="divide-y">
            {constraints.map((c) => (
              <tr key={c.id}>
                <td className="p-3">
                  <span className={`px-2 py-0.5 rounded text-xs font-semibold ${c.constraintType === 'HARD' ? 'bg-red-100 text-red-800' : 'bg-blue-100 text-blue-800'}`}>
                    {c.constraintType}
                  </span>
                </td>
                <td className="p-3 font-medium">{c.name}</td>
                <td className="p-3 text-slate-500 text-xs">{c.description}</td>
                <td className="p-3">
                  <input
                    type="number"
                    min={0}
                    max={100}
                    disabled={c.constraintType === 'HARD'}
                    defaultValue={c.weight}
                    onBlur={(e) => updateItem(c, { weight: Number(e.target.value) })}
                    className="w-20 px-2 py-1 border rounded text-sm disabled:bg-slate-100"
                  />
                </td>
                <td className="p-3">
                  <input
                    type="checkbox"
                    disabled={c.constraintType === 'HARD'}
                    checked={c.isEnabled}
                    onChange={(e) => updateItem(c, { isEnabled: e.target.checked })}
                    className="w-4 h-4 accent-blue-600"
                  />
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
}
