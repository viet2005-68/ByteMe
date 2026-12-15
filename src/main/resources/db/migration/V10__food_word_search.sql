-- Existing databases only. Fresh installations already include this index in schema.sql.
ALTER TABLE foods ADD FULLTEXT INDEX ft_foods_name_description (name, description);
