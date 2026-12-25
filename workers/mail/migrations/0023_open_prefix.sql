-- A domain without catch-all may still accept made-up addresses that start with a prefix ("jh-": one for each job
-- application, handed out by Coco Jobs without telling Mail).
ALTER TABLE accounts ADD COLUMN open_prefix TEXT;
