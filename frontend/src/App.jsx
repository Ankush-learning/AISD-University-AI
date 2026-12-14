import React from 'react';
import { BrowserRouter, Routes, Route, Navigate } from 'react-router-dom';
import { AuthProvider, useAuth } from './context/AuthContext';
import Layout from './components/Layout';
import LoginPage from './pages/LoginPage';
import DashboardPage from './pages/DashboardPage';
import DepartmentsPage from './pages/DepartmentsPage';
import FacultyPage from './pages/FacultyPage';
import CoursesPage from './pages/CoursesPage';
import SectionsPage from './pages/SectionsPage';
import RoomsPage from './pages/RoomsPage';
import AvailabilityPage from './pages/AvailabilityPage';
import ConstraintsPage from './pages/ConstraintsPage';
import GeneratePage from './pages/GeneratePage';
import ReallocationPage from './pages/ReallocationPage';
import AgentCopilotPage from './pages/AgentCopilotPage';
import TimetableViewerPage from './pages/TimetableViewerPage';
import ConflictsPage from './pages/ConflictsPage';
import FacultyTimetablePage from './pages/FacultyTimetablePage';
import StudentTimetablePage from './pages/StudentTimetablePage';
import AnalyticsPage from './pages/AnalyticsPage';

function PrivateRoute({ children }) {
  const { user } = useAuth();
  return user ? <Layout>{children}</Layout> : <Navigate to="/login" replace />;
}

export default function App() {
  return (
    <AuthProvider>
      <BrowserRouter>
        <Routes>
          <Route path="/login" element={<LoginPage />} />
          <Route path="/" element={<PrivateRoute><DashboardPage /></PrivateRoute>} />
          <Route path="/departments" element={<PrivateRoute><DepartmentsPage /></PrivateRoute>} />
          <Route path="/faculty" element={<PrivateRoute><FacultyPage /></PrivateRoute>} />
          <Route path="/courses" element={<PrivateRoute><CoursesPage /></PrivateRoute>} />
          <Route path="/sections" element={<PrivateRoute><SectionsPage /></PrivateRoute>} />
          <Route path="/rooms" element={<PrivateRoute><RoomsPage /></PrivateRoute>} />
          <Route path="/availability" element={<PrivateRoute><AvailabilityPage /></PrivateRoute>} />
          <Route path="/constraints" element={<PrivateRoute><ConstraintsPage /></PrivateRoute>} />
          <Route path="/generate" element={<PrivateRoute><GeneratePage /></PrivateRoute>} />
          <Route path="/reallocate" element={<PrivateRoute><ReallocationPage /></PrivateRoute>} />
          <Route path="/agent" element={<PrivateRoute><AgentCopilotPage /></PrivateRoute>} />
          <Route path="/timetables" element={<PrivateRoute><TimetableViewerPage /></PrivateRoute>} />
          <Route path="/conflicts" element={<PrivateRoute><ConflictsPage /></PrivateRoute>} />
          <Route path="/faculty-timetable" element={<PrivateRoute><FacultyTimetablePage /></PrivateRoute>} />
          <Route path="/student-timetable" element={<PrivateRoute><StudentTimetablePage /></PrivateRoute>} />
          <Route path="/analytics" element={<PrivateRoute><AnalyticsPage /></PrivateRoute>} />
          <Route path="*" element={<Navigate to="/" replace />} />
        </Routes>
      </BrowserRouter>
    </AuthProvider>
  );
}
