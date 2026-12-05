DROP TABLE IF EXISTS deck_invites;
--
DROP TABLE deck_members;
--
DROP INDEX decks_by_owner;
--
ALTER TABLE decks DROP COLUMN owner_id;
--
DROP TABLE users;
