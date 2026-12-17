# Starts the Python AI Scheduling Engine (port 8001) and React Frontend (port 5173)
# Run Spring Boot (TimetableSystemApplication) directly in IntelliJ IDEA (port 8080)

$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$envFlag = if (Test-Path "$root\scheduler-engine\.env") { "--env-file .env" } else { "" }

Write-Host "Starting Python OR-Tools AI Scheduling & Reallocation Engine on http://localhost:8001 ..." -ForegroundColor Cyan
Start-Process pwsh -ArgumentList "-NoExit", "-Command", "Set-Location '$root\scheduler-engine'; .\.venv\Scripts\uvicorn app.main:app --reload --port 8001 $envFlag"

Write-Host "Starting React Frontend Dashboard on http://localhost:5173 ..." -ForegroundColor Green
Start-Process pwsh -ArgumentList "-NoExit", "-Command", "Set-Location '$root\frontend'; npm run dev"

Write-Host "`nNext: Run TimetableSystemApplication in IntelliJ IDEA (http://localhost:8080)." -ForegroundColor Yellow
Write-Host "Demo Login: admin@university.edu / password123" -ForegroundColor Yellow
