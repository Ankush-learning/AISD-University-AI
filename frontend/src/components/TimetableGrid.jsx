import React from 'react';
import { Printer } from 'lucide-react';

const DAYS = [
  { id: 1, name: 'Monday' },
  { id: 2, name: 'Tuesday' },
  { id: 3, name: 'Wednesday' },
  { id: 4, name: 'Thursday' },
  { id: 5, name: 'Friday' },
  { id: 6, name: 'Saturday' },
];

export default function TimetableGrid({ entries = [], timeSlots = [], title, selectedDay = '' }) {
  // Unique slot_index rows across the week
  const rowMap = new Map();
  timeSlots.forEach((s) => {
    if (!rowMap.has(s.slotIndex)) {
      rowMap.set(s.slotIndex, {
        slotIndex: s.slotIndex,
        startTime: s.startTime?.slice(0, 5),
        endTime: s.endTime?.slice(0, 5),
        isBreak: s.isBreak,
      });
    }
  });
  const rows = Array.from(rowMap.values()).sort((a, b) => a.slotIndex - b.slotIndex);
  const visibleDays = selectedDay ? DAYS.filter((d) => String(d.id) === String(selectedDay)) : DAYS;

  // Map (dayOfWeek, slotIndex) -> matching entries
  const slotById = new Map(timeSlots.map((s) => [s.id, s]));
  const cellEntries = (dayId, slotIndex) => {
    return entries.filter((e) => {
      const occIds = e.occupiedSlotIds?.length ? e.occupiedSlotIds : [e.startTimeSlotId];
      return occIds.some((sid) => {
        const ts = slotById.get(sid);
        return ts && ts.dayOfWeek === dayId && ts.slotIndex === slotIndex;
      });
    });
  };

  return (
    <div className="bg-white border border-slate-200 rounded-lg shadow-sm overflow-hidden">
      <div className="px-5 py-3.5 border-b border-slate-200 flex items-center justify-between">
        <div>
          <h3 className="font-semibold text-slate-900">{title || 'Weekly Timetable Grid'}</h3>
          <div className="flex items-center gap-4 mt-1 text-xs text-slate-500">
            <span className="inline-flex items-center gap-1.5">
              <span className="w-2.5 h-2.5 rounded-sm bg-blue-100 border border-blue-400"></span>
              Lecture
            </span>
            <span className="inline-flex items-center gap-1.5">
              <span className="w-2.5 h-2.5 rounded-sm bg-emerald-100 border border-emerald-500"></span>
              Laboratory (Multi-Period)
            </span>
          </div>
        </div>
        <button
          onClick={() => window.print()}
          className="no-print inline-flex items-center gap-2 px-3 py-1.5 rounded-md bg-navy-900 hover:bg-navy-800 text-white text-xs font-medium"
        >
          <Printer className="w-3.5 h-3.5" />
          Export PDF
        </button>
      </div>

      <div className="overflow-x-auto">
        <table className="w-full border-collapse text-left">
          <thead>
            <tr className="bg-slate-100 text-slate-700 text-xs uppercase tracking-wider">
              <th className="p-3 border-b border-r border-slate-200 w-32">Time Slot</th>
              {visibleDays.map((d) => (
                <th key={d.id} className="p-3 border-b border-r border-slate-200 min-w-[165px]">
                  {d.name}
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {rows.map((row) => (
              <tr key={row.slotIndex} className={row.isBreak ? 'bg-amber-50/70' : 'bg-white'}>
                <td className="p-3 border-b border-r border-slate-200 text-xs font-medium text-slate-700 whitespace-nowrap">
                  <div>{row.startTime} – {row.endTime}</div>
                  <div className="text-[11px] text-slate-400">
                    {row.isBreak ? 'Break' : `Period ${row.slotIndex}`}
                  </div>
                </td>
                {visibleDays.map((day) => {
                  if (row.isBreak) {
                    return (
                      <td key={day.id} className="p-2 border-b border-r border-slate-200 text-center text-xs text-amber-700 font-medium">
                        Lunch Break
                      </td>
                    );
                  }
                  const items = cellEntries(day.id, row.slotIndex);
                  return (
                    <td key={day.id} className="p-2 border-b border-r border-slate-200 align-top">
                      <div className="space-y-1.5">
                        {items.map((item) => {
                          const isLab = item.sessionType === 'LAB';
                          return (
                            <div
                              key={`${item.entryId}-${day.id}-${row.slotIndex}`}
                              className={`p-2 rounded-md border text-xs ${
                                isLab
                                  ? 'bg-emerald-50 border-emerald-300 text-emerald-950'
                                  : 'bg-blue-50 border-blue-200 text-slate-900'
                              }`}
                            >
                              <div className="flex items-center justify-between gap-1 font-semibold">
                                <span>{item.courseCode}</span>
                                <span className={`px-1.5 py-0.5 rounded text-[10px] ${
                                  isLab ? 'bg-emerald-200 text-emerald-900' : 'bg-blue-200 text-blue-900'
                                }`}>
                                  {item.sessionType} {item.durationSlots > 1 ? `(${item.durationSlots}h)` : ''}
                                </span>
                              </div>
                              <div className="font-medium truncate mt-0.5" title={item.courseTitle}>
                                {item.courseTitle}
                              </div>
                              <div className="text-[11px] text-slate-600 mt-1">
                                {item.facultyName}
                              </div>
                              <div className="flex items-center justify-between text-[11px] text-slate-500 mt-0.5">
                                <span>Room: <strong className="text-slate-700">{item.roomNumber}</strong></span>
                                <span className="font-medium text-slate-700">{item.sectionName}</span>
                              </div>
                            </div>
                          );
                        })}
                      </div>
                    </td>
                  );
                })}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
}
