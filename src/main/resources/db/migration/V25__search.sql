-- Search (2026-12-12).
-- profiles.username: the account's username, kept here so people can be searched by it. Set only for verified
-- accounts (finmates-main sends it when the email is verified, renames update it, a backfill fills older rows).
-- Results are re-checked against finmates-main (active, verified) before they are shown.
ALTER TABLE profiles ADD COLUMN IF NOT EXISTS username VARCHAR(64);

-- Who can find this person in search: EVERYONE, MEMBERS (signed-in users), MATES (people they follow back),
-- NOBODY (direct links still work).
ALTER TABLE profiles ADD COLUMN IF NOT EXISTS search_visibility VARCHAR(20) NOT NULL DEFAULT 'EVERYONE';
ALTER TABLE profiles ADD CONSTRAINT profiles_search_visibility_check
    CHECK (search_visibility IN ('EVERYONE', 'MEMBERS', 'MATES', 'NOBODY'));

-- Whether search engines (Google...) may index the public profile page.
ALTER TABLE profiles ADD COLUMN IF NOT EXISTS search_engines BOOLEAN NOT NULL DEFAULT TRUE;

CREATE INDEX IF NOT EXISTS profiles_username_lower ON profiles (lower(username));

-- Post search: words in the text ('simple' config, so tickers and names are not stemmed).
CREATE INDEX IF NOT EXISTS posts_content_search ON posts USING gin (to_tsvector('simple', content))
    WHERE status = 'ACTIVE';
