-- What the application form of a job asks for: JSON [{ question, required, options, max }]; '' when nobody could see it, NULL while nobody looked.
ALTER TABLE jobs ADD COLUMN form TEXT;
