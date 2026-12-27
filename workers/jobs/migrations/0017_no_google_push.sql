-- Google's push is only Coco Hub's: a phone still registered for it gets nothing until its app registers again.
UPDATE devices SET push_transport = 'none', push_token = NULL WHERE push_transport = 'fcm';
