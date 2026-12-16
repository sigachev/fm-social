-- A post can carry one share card (fm-messaging share_card.code). The card itself lives in fm-messaging; the app loads
-- it as the viewer, so a revoked card shows "No longer available" in every post that carried it.
ALTER TABLE posts ADD COLUMN card_code VARCHAR(12);
