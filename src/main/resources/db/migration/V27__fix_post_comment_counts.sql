-- Deleting a comment twice lowered posts.comment_count twice, and a moderator's removal or restore didn't change it.
-- The code keeps it right from now on; this brings the existing numbers back in line.
UPDATE posts p SET comment_count = n.visible
FROM (SELECT p2.id, COUNT(c.id) AS visible
      FROM posts p2 LEFT JOIN comments c ON c.target_type = 'POST' AND c.target_id = p2.id AND c.status = 'ACTIVE'
      GROUP BY p2.id) n
WHERE n.id = p.id AND p.comment_count <> n.visible;
