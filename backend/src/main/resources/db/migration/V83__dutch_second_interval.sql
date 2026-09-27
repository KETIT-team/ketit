-- Optional seconds override; existing auctions retain their minute intervals.
ALTER TABLE listing_dutch ADD COLUMN step_interval_sec INT NULL;
