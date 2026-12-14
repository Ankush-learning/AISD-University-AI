import React, { useEffect, useState } from 'react';
import api from '../api/client';
import { useAuth } from '../context/AuthContext';

export default function AvailabilityPage() {
  const { user } = useAuth();
  const [facultyList, setFacultyList] = useState([]);
  const [selectedFacultyId, setSelectedFacultyId] = useState(user?.facultyId || '');
  const [slots, setSlots] = useState([]);
  const [unavailIds, setUnavailIds] = useState(new Set());
  const [prefIds, setPrefIds] = useState(new Set());
  const [savedMsg, setSavedMsg] = useState('');

  useEffect(() => {
    api.get('/time-slots').then((r) => setSlots(r.data.filter((s) => !s.isBreak)));
    api.get('/faculty').then((r) => {
      setFacultyList(r.data);
      if (!selectedFacultyId && r.data.length > 0) setSelectedFacultyId(r.data[0].id);
    });
  }, []);

  useEffect(() => {
    if (!selectedFacultyId) return;
    api.get(`/faculty/${selectedFacultyId}/availability`).then((r) => {
      setUnavailIds(new Set(r.data.filter((a) => !a.isAvailable).map((a) => a.timeSlot.id)));
    });
    api.get(`/faculty/${selectedFacultyId}/preferences`).then((r) => {
      setPrefIds(new Set(r.data.filter((p) => p.preferenceLevel === 'PREFERRED').map((p) => p.timeSlot.id)));
    });
  }, [selectedFacultyId]);

  const toggleSlot = (slotId) => {
    // Cycle: Available -> Preferred -> Unavailable -> Available
    const nextUnavail = new Set(unavailIds);
    const nextPref = new Set(prefIds);
    if (nextPref.has(slotId)) {
      nextPref.delete(slotId);
      nextUnavail.add(slotId);
    } else if (nextUnavail.has(slotId)) {
      nextUnavail.delete(slotId);
    } else {
      nextPref.add(slotId);
    }
    setUnavailIds(nextUnavail);
    setPrefIds(nextPref);
  };

  const handleSave = async () => {
    await api.put(`/faculty/${selectedFacultyId}/availability`,
      Array.from(unavailIds).map((id) => ({ timeSlotId: id, isAvailable: false, reason: 'Marked unavailable' }))
    );
    await api.put(`/faculty/${selectedFacultyId}/preferences`,
      Array.from(prefIds).map((id) => ({ timeSlotId: id, preferenceLevel: 'PREFERRED', weight: 10 }))
    );
    setSavedMsg('Availability and preferences saved.');
    setTimeout(() => setSavedMsg(''), 3000);
  };

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h2 className="text-2xl font-bold text-slate-900">Faculty Availability & Preferences</h2>
          <p className="text-sm text-slate-500">Click any slot to cycle: Available → Preferred → Unavailable</p>
        </div>
        <div className="flex items-center gap-3">
          {user?.role === 'ADMIN' && (
            <select value={selectedFacultyId} onChange={(e) => setSelectedFacultyId(e.target.value)} className="px-3 py-2 border rounded-md text-sm bg-white">
              {facultyList.map((f) => <option key={f.id} value={f.id}>{f.user?.fullName} ({f.department?.code})</option>)}
            </select>
          )}
          <button onClick={handleSave} className="px-4 py-2 bg-blue-600 hover:bg-blue-700 text-white rounded-md text-sm font-medium">
            Save Changes
          </button>
        </div>
      </div>

      {savedMsg && <div className="p-3 bg-emerald-50 border border-emerald-200 text-emerald-800 text-sm rounded-md">{savedMsg}</div>}

      <div className="grid grid-cols-2 sm:grid-cols-3 md:grid-cols-6 gap-2.5">
        {slots.map((s) => {
          const isUnavail = unavailIds.has(s.id);
          const isPref = prefIds.has(s.id);
          return (
            <button
              key={s.id}
              onClick={() => toggleSlot(s.id)}
              className={`p-3 rounded-lg border text-left text-xs transition-colors ${
                isUnavail ? 'bg-red-50 border-red-300 text-red-900' :
                isPref ? 'bg-emerald-50 border-emerald-400 text-emerald-900' :
                'bg-white border-slate-200 text-slate-700 hover:bg-slate-50'
              }`}
            >
              <div className="font-semibold">{s.label}</div>
              <div className="text-[11px] opacity-75">{s.startTime?.slice(0, 5)}–{s.endTime?.slice(0, 5)}</div>
              <div className="mt-1.5 font-medium text-[10px] uppercase">
                {isUnavail ? 'Unavailable' : isPref ? 'Preferred' : 'Available'}
              </div>
            </button>
          );
        })}
      </div>
    </div>
  );
}
