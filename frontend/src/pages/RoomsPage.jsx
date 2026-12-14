import React, { useEffect, useState } from 'react';
import api from '../api/client';

export default function RoomsPage() {
  const [rooms, setRooms] = useState([]);
  const [features, setFeatures] = useState([]);
  const [form, setForm] = useState({ roomNumber: '', name: '', building: 'Academic Block A', floor: 1, capacity: 60, roomType: 'CLASSROOM', featureIds: [] });

  const load = () => {
    api.get('/rooms').then((r) => setRooms(r.data));
    api.get('/room-features').then((r) => setFeatures(r.data));
  };
  useEffect(() => { load(); }, []);

  const handleCreate = async (e) => {
    e.preventDefault();
    await api.post('/rooms', form);
    setForm({ ...form, roomNumber: '', name: '', featureIds: [] });
    load();
  };

  return (
    <div className="space-y-6">
      <h2 className="text-2xl font-bold text-slate-900">Classrooms & Laboratories</h2>

      <form onSubmit={handleCreate} className="bg-white border border-slate-200 rounded-lg p-5 grid grid-cols-1 md:grid-cols-6 gap-3">
        <input placeholder="Room No (LH-401)" required value={form.roomNumber} onChange={(e) => setForm({ ...form, roomNumber: e.target.value })} className="px-3 py-2 border rounded-md text-sm" />
        <input placeholder="Room Name" required value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} className="px-3 py-2 border rounded-md text-sm" />
        <input placeholder="Building" required value={form.building} onChange={(e) => setForm({ ...form, building: e.target.value })} className="px-3 py-2 border rounded-md text-sm" />
        <input type="number" min={10} placeholder="Capacity" required value={form.capacity} onChange={(e) => setForm({ ...form, capacity: Number(e.target.value) })} className="px-3 py-2 border rounded-md text-sm" />
        <select value={form.roomType} onChange={(e) => setForm({ ...form, roomType: e.target.value })} className="px-3 py-2 border rounded-md text-sm">
          <option value="CLASSROOM">CLASSROOM</option>
          <option value="LAB">LAB</option>
          <option value="AUDITORIUM">AUDITORIUM</option>
        </select>
        <button className="px-4 py-2 bg-blue-600 text-white rounded-md text-sm font-medium">Add Room</button>
      </form>

      <div className="bg-white border border-slate-200 rounded-lg overflow-hidden">
        <table className="w-full text-sm text-left">
          <thead className="bg-slate-50 border-b text-xs uppercase text-slate-500">
            <tr><th className="p-3">Room No</th><th className="p-3">Name</th><th className="p-3">Building</th><th className="p-3">Type</th><th className="p-3">Capacity</th><th className="p-3">Features</th></tr>
          </thead>
          <tbody className="divide-y">
            {rooms.map((r) => (
              <tr key={r.id}>
                <td className="p-3 font-semibold text-blue-700">{r.roomNumber}</td>
                <td className="p-3">{r.name}</td>
                <td className="p-3 text-slate-600">{r.building}</td>
                <td className="p-3"><span className={`px-2 py-0.5 rounded text-xs font-medium ${r.roomType === 'LAB' ? 'bg-emerald-100 text-emerald-800' : 'bg-slate-100 text-slate-800'}`}>{r.roomType}</span></td>
                <td className="p-3">{r.capacity}</td>
                <td className="p-3 text-xs text-slate-500">{r.features?.map((f) => f.name).join(', ') || '—'}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
}
