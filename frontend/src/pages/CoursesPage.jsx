import React, { useEffect, useState } from 'react';
import api from '../api/client';

export default function CoursesPage() {
  const [courses, setCourses] = useState([]);
  const [offerings, setOfferings] = useState([]);
  const [electiveGroups, setElectiveGroups] = useState([]);
  const [departments, setDepartments] = useState([]);
  const [sections, setSections] = useState([]);
  const [faculty, setFaculty] = useState([]);
  const [courseForm, setCourseForm] = useState({ code: '', title: '', departmentId: 1, credits: 4, difficultyLevel: 3, isElective: false });
  const [offForm, setOffForm] = useState({ courseId: 1, sectionId: 1, facultyId: 1, sessionsPerWeek: 3, durationSlots: 1, sessionType: 'LECTURE', requiredRoomType: 'CLASSROOM' });

  const load = () => {
    api.get('/courses').then((r) => setCourses(r.data));
    api.get('/course-offerings').then((r) => setOfferings(r.data));
    api.get('/elective-groups').then((r) => setElectiveGroups(r.data));
    api.get('/departments').then((r) => setDepartments(r.data));
    api.get('/sections').then((r) => setSections(r.data));
    api.get('/faculty').then((r) => setFaculty(r.data));
  };
  useEffect(() => { load(); }, []);

  const addCourse = async (e) => {
    e.preventDefault();
    await api.post('/courses', courseForm);
    setCourseForm({ ...courseForm, code: '', title: '' });
    load();
  };

  const addOffering = async (e) => {
    e.preventDefault();
    await api.post('/course-offerings', offForm);
    load();
  };

  return (
    <div className="space-y-8">
      <div>
        <h2 className="text-2xl font-bold text-slate-900 mb-4">Courses</h2>
        <form onSubmit={addCourse} className="bg-white border border-slate-200 rounded-lg p-4 grid grid-cols-1 md:grid-cols-6 gap-3 mb-4">
          <input placeholder="Code (CS301)" required value={courseForm.code} onChange={(e) => setCourseForm({ ...courseForm, code: e.target.value })} className="px-3 py-2 border rounded-md text-sm" />
          <input placeholder="Course Title" required value={courseForm.title} onChange={(e) => setCourseForm({ ...courseForm, title: e.target.value })} className="px-3 py-2 border rounded-md text-sm md:col-span-2" />
          <select value={courseForm.departmentId} onChange={(e) => setCourseForm({ ...courseForm, departmentId: Number(e.target.value) })} className="px-3 py-2 border rounded-md text-sm">
            {departments.map((d) => <option key={d.id} value={d.id}>{d.code}</option>)}
          </select>
          <label className="flex items-center gap-2 text-xs text-slate-700 px-2">
            <input type="checkbox" checked={courseForm.isElective} onChange={(e) => setCourseForm({ ...courseForm, isElective: e.target.checked })} />
            Elective Course
          </label>
          <button className="px-4 py-2 bg-blue-600 text-white rounded-md text-sm font-medium">Add Course</button>
        </form>

        <div className="bg-white border border-slate-200 rounded-lg overflow-hidden">
          <table className="w-full text-sm text-left">
            <thead className="bg-slate-50 border-b text-xs uppercase text-slate-500">
              <tr><th className="p-3">Code</th><th className="p-3">Title</th><th className="p-3">Dept</th><th className="p-3">Type</th><th className="p-3">Difficulty</th></tr>
            </thead>
            <tbody className="divide-y">
              {courses.map((c) => (
                <tr key={c.id}>
                  <td className="p-3 font-semibold text-blue-700">{c.code}</td>
                  <td className="p-3">{c.title}</td>
                  <td className="p-3">{c.department?.code}</td>
                  <td className="p-3">
                    <span className={`px-2 py-0.5 rounded text-xs font-medium ${c.isElective ? 'bg-purple-100 text-purple-800' : 'bg-slate-100 text-slate-700'}`}>
                      {c.isElective ? 'Elective' : 'Core'}
                    </span>
                  </td>
                  <td className="p-3">{c.difficultyLevel}/5</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>

      <div>
        <h2 className="text-xl font-bold text-slate-900 mb-3">Student Elective Groups</h2>
        <div className="bg-white border border-slate-200 rounded-lg overflow-hidden">
          <table className="w-full text-sm text-left">
            <thead className="bg-slate-50 border-b text-xs uppercase text-slate-500">
              <tr><th className="p-3">Code</th><th className="p-3">Elective Basket</th><th className="p-3">Section</th><th className="p-3">Mode</th><th className="p-3">Linked Electives</th></tr>
            </thead>
            <tbody className="divide-y">
              {electiveGroups.map((g) => (
                <tr key={g.id}>
                  <td className="p-3 font-mono text-xs text-purple-700 font-semibold">{g.code}</td>
                  <td className="p-3 font-medium">{g.name}</td>
                  <td className="p-3">{g.section?.name}</td>
                  <td className="p-3"><span className="px-2 py-0.5 rounded bg-purple-50 text-purple-800 text-xs">{g.mustBeParallel ? 'Synchronized Parallel' : 'Non-Overlapping Pool'}</span></td>
                  <td className="p-3 text-xs text-slate-600">{g.offerings?.map((o) => `${o.course?.code} (${o.faculty?.user?.fullName})`).join(' | ')}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>

      <div>
        <h2 className="text-xl font-bold text-slate-900 mb-4">Course Offerings (Subject Assignments)</h2>
        <form onSubmit={addOffering} className="bg-white border border-slate-200 rounded-lg p-4 grid grid-cols-1 md:grid-cols-6 gap-3 mb-4">
          <select value={offForm.courseId} onChange={(e) => setOffForm({ ...offForm, courseId: Number(e.target.value) })} className="px-3 py-2 border rounded-md text-sm">
            {courses.map((c) => <option key={c.id} value={c.id}>{c.code}</option>)}
          </select>
          <select value={offForm.sectionId} onChange={(e) => setOffForm({ ...offForm, sectionId: Number(e.target.value) })} className="px-3 py-2 border rounded-md text-sm">
            {sections.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}
          </select>
          <select value={offForm.facultyId} onChange={(e) => setOffForm({ ...offForm, facultyId: Number(e.target.value) })} className="px-3 py-2 border rounded-md text-sm">
            {faculty.map((f) => <option key={f.id} value={f.id}>{f.user?.fullName}</option>)}
          </select>
          <select value={offForm.sessionType} onChange={(e) => setOffForm({ ...offForm, sessionType: e.target.value, requiredRoomType: e.target.value === 'LAB' ? 'LAB' : 'CLASSROOM', durationSlots: e.target.value === 'LAB' ? 2 : 1 })} className="px-3 py-2 border rounded-md text-sm">
            <option value="LECTURE">LECTURE</option>
            <option value="LAB">LAB</option>
          </select>
          <input type="number" min={1} max={6} value={offForm.sessionsPerWeek} onChange={(e) => setOffForm({ ...offForm, sessionsPerWeek: Number(e.target.value) })} className="px-3 py-2 border rounded-md text-sm" />
          <button className="px-4 py-2 bg-navy-900 text-white rounded-md text-sm font-medium">Assign Offering</button>
        </form>

        <div className="bg-white border border-slate-200 rounded-lg overflow-hidden">
          <table className="w-full text-sm text-left">
            <thead className="bg-slate-50 border-b text-xs uppercase text-slate-500">
              <tr><th className="p-3">Course</th><th className="p-3">Section</th><th className="p-3">Faculty</th><th className="p-3">Type</th><th className="p-3">Sessions/Wk</th><th className="p-3">Duration</th></tr>
            </thead>
            <tbody className="divide-y">
              {offerings.map((o) => (
                <tr key={o.id}>
                  <td className="p-3 font-medium">{o.course?.code} — {o.course?.title}</td>
                  <td className="p-3">{o.section?.name}</td>
                  <td className="p-3">{o.faculty?.user?.fullName}</td>
                  <td className="p-3"><span className={`px-2 py-0.5 rounded text-xs font-medium ${o.sessionType === 'LAB' ? 'bg-emerald-100 text-emerald-800' : 'bg-blue-100 text-blue-800'}`}>{o.sessionType}</span></td>
                  <td className="p-3">{o.sessionsPerWeek}</td>
                  <td className="p-3">{o.durationSlots} slot(s)</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  );
}
