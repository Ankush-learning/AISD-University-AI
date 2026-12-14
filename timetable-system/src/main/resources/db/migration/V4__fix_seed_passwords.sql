-- Updates seeded demo accounts to verified Spring BCrypt hash for 'password123'
UPDATE users
SET password_hash = '$2a$10$jKrkHspgu40CM79NAHF6UeKIyDbX6MNSeCA/hIDs8C1qbUP2cx81K'
WHERE email LIKE '%@university.edu';
