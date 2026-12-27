-- Google's push is only Coco Hub's: a phone still registered for it gets nothing until its app registers again.
UPDATE devices SET transport = 'none', token = NULL WHERE transport = 'fcm';
