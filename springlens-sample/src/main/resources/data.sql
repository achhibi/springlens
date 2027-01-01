-- Sample data for SpringLens testing

INSERT INTO users (name, email, status, created_at) VALUES
  ('Alice Johnson', 'alice@example.com', 'ACTIVE', 1704067200000),
  ('Bob Smith', 'bob@example.com', 'ACTIVE', 1704153600000),
  ('Carol White', 'carol@example.com', 'SUSPENDED', 1704240000000),
  ('David Brown', 'david@example.com', 'INACTIVE', 1704326400000);

INSERT INTO products (name, sku, category, price, quantity, owner_id) VALUES
  ('Laptop Pro', 'LT-001', 'Electronics', 1299.99, 5, 1),
  ('Wireless Mouse', 'MS-001', 'Electronics', 29.99, 50, 1),
  ('USB-C Cable', 'CB-001', 'Accessories', 12.99, 100, 2),
  ('Monitor 4K', 'MON-001', 'Electronics', 399.99, 10, 2),
  ('Mechanical Keyboard', 'KB-001', 'Electronics', 149.99, 25, 3),
  ('Desk Lamp', 'LMP-001', 'Accessories', 49.99, 15, 3),
  ('Phone Stand', 'ST-001', 'Accessories', 19.99, 75, 4),
  ('Battery Pack', 'BAT-001', 'Accessories', 59.99, 30, 4);
