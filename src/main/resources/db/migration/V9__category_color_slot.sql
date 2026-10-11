-- Every category gets its own colour: an index into the twelve --cat-N colours of app.css, never a hex value,
-- so the palette can follow the light and dark themes. The DEFAULT only covers raw SQL inserts (imports,
-- scripts); the application always picks the user's least-used slot when it creates a category.

ALTER TABLE categories ADD COLUMN color_slot SMALLINT DEFAULT 1;

-- Existing categories: per user, in id order, cycling through the twelve slots (1..12, then 1 again).
UPDATE categories SET color_slot = MOD((SELECT COUNT(*) FROM categories earlier WHERE earlier.user_id = categories.user_id AND earlier.id < categories.id), 12) + 1;

ALTER TABLE categories ALTER COLUMN color_slot SET NOT NULL;
ALTER TABLE categories ADD CONSTRAINT ck_categories_color_slot CHECK (color_slot BETWEEN 1 AND 12);
