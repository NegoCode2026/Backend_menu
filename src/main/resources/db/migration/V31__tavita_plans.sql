ALTER TABLE users ADD COLUMN legal_version varchar(40), ADD COLUMN legal_accepted_at timestamptz;
ALTER TABLE plans ADD COLUMN sites_limit integer, ADD COLUMN tables_limit integer,
 ADD COLUMN users_limit integer, ADD COLUMN orders_limit integer, ADD COLUMN storage_gb integer;
UPDATE plans SET active=false WHERE code='NEGOCODE';
INSERT INTO plans(code,name,description,price_monthly,sites_limit,tables_limit,users_limit,orders_limit,storage_gb) VALUES
 ('STARTER','Tavita Starter','Para restaurantes pequeños',49900,1,10,5,500,1),
 ('BUSINESS','Tavita Business','Para restaurantes en crecimiento',89900,1,25,NULL,2000,5),
 ('TAVITA_PRO','Tavita Pro','Para operar varias sedes',149900,3,50,NULL,5000,20),
 ('ENTERPRISE','Tavita Enterprise','Condiciones personalizadas por cotización',299900,NULL,NULL,NULL,NULL,NULL);

CREATE INDEX IF NOT EXISTS orders_tenant_month ON orders(restaurant_id,created_at);
CREATE FUNCTION tavita_usage(site bigint, metric text) RETURNS bigint LANGUAGE plpgsql STABLE AS $$
DECLARE ids bigint[];
BEGIN
 SELECT array_agg(id) INTO ids FROM restaurants WHERE id=site OR parent_restaurant_id=site;
 CASE metric
 WHEN 'sites' THEN RETURN cardinality(ids);
 WHEN 'tables' THEN RETURN (SELECT count(*) FROM restaurant_tables WHERE restaurant_id=ANY(ids));
 WHEN 'users' THEN RETURN (SELECT count(*) FROM users WHERE active AND restaurant_id=ANY(ids));
 WHEN 'orders' THEN RETURN (SELECT count(*) FROM orders WHERE restaurant_id=ANY(ids)
   AND created_at >= date_trunc('month',now(),'America/Bogota'));
 WHEN 'bytes' THEN RETURN
   (SELECT coalesce(sum(octet_length(image_url)),0) FROM products WHERE restaurant_id=ANY(ids) AND image_url LIKE 'data:%')
   + (SELECT coalesce(sum(octet_length(logo_url)),0) FROM restaurants WHERE id=ANY(ids) AND logo_url LIKE 'data:%');
 ELSE RAISE EXCEPTION 'Unknown metric';
 END CASE;
END $$;

CREATE FUNCTION tavita_quota() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE root_id bigint; metric text:=TG_ARGV[0]; cap bigint; delta bigint:=1; value_new text; value_old text;
BEGIN
 IF TG_TABLE_NAME='restaurants' THEN
   root_id:=coalesce(NEW.parent_restaurant_id,NEW.id);
   IF metric='sites' AND NEW.parent_restaurant_id IS NULL THEN RETURN NEW; END IF;
 ELSE
   SELECT coalesce(parent_restaurant_id,id) INTO root_id FROM restaurants WHERE id=NEW.restaurant_id;
 END IF;
 IF root_id IS NULL THEN RETURN NEW; END IF;
 IF metric='users' THEN
   IF NOT NEW.active THEN RETURN NEW; END IF;
   IF TG_OP='UPDATE' AND OLD.active AND OLD.restaurant_id=NEW.restaurant_id THEN RETURN NEW; END IF;
 END IF;
 IF metric='bytes' THEN
   value_new:=to_jsonb(NEW)->>TG_ARGV[1];
   IF TG_OP='UPDATE' THEN value_old:=to_jsonb(OLD)->>TG_ARGV[1]; END IF;
   delta:=(CASE WHEN value_new LIKE 'data:%' THEN octet_length(value_new) ELSE 0 END)
         -(CASE WHEN value_old LIKE 'data:%' THEN octet_length(value_old) ELSE 0 END);
   IF delta<=0 THEN RETURN NEW; END IF;
 END IF;
 PERFORM pg_advisory_xact_lock(-root_id);
 SELECT CASE metric WHEN 'sites' THEN p.sites_limit WHEN 'tables' THEN p.tables_limit
   WHEN 'users' THEN p.users_limit WHEN 'orders' THEN p.orders_limit WHEN 'bytes' THEN p.storage_gb::bigint*1073741824 END
 INTO cap FROM subscriptions s JOIN plans p ON p.id=s.plan_id
 WHERE s.restaurant_id=root_id AND s.status='ACTIVE' AND (s.ends_at IS NULL OR s.ends_at>now())
 ORDER BY s.created_at DESC,s.id DESC LIMIT 1;
 IF NOT FOUND AND EXISTS (SELECT 1 FROM subscriptions s JOIN plans p ON p.id=s.plan_id WHERE s.restaurant_id=root_id AND p.sites_limit IS NOT NULL AND s.status IN ('CANCELLED','EXPIRED','ACTIVE')) THEN
   SELECT CASE metric WHEN 'sites' THEN sites_limit WHEN 'tables' THEN tables_limit WHEN 'users' THEN users_limit WHEN 'orders' THEN orders_limit WHEN 'bytes' THEN storage_gb::bigint*1073741824 END INTO cap FROM plans WHERE code='STARTER';
 END IF;
 IF cap IS NOT NULL AND tavita_usage(root_id,metric)+delta>cap THEN
   RAISE EXCEPTION 'TAVITA_LIMIT_%',metric USING ERRCODE='23514';
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER check_sites BEFORE INSERT ON restaurants FOR EACH ROW EXECUTE FUNCTION tavita_quota('sites');
CREATE TRIGGER check_tables BEFORE INSERT ON restaurant_tables FOR EACH ROW EXECUTE FUNCTION tavita_quota('tables');
CREATE TRIGGER check_staff BEFORE INSERT OR UPDATE OF active,restaurant_id ON users FOR EACH ROW EXECUTE FUNCTION tavita_quota('users');
CREATE TRIGGER check_orders BEFORE INSERT ON orders FOR EACH ROW EXECUTE FUNCTION tavita_quota('orders');
CREATE TRIGGER check_images BEFORE INSERT OR UPDATE OF image_url ON products FOR EACH ROW EXECUTE FUNCTION tavita_quota('bytes','image_url');
CREATE TRIGGER check_logos BEFORE INSERT OR UPDATE OF logo_url ON restaurants FOR EACH ROW EXECUTE FUNCTION tavita_quota('bytes','logo_url');
