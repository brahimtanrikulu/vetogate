create table orders (
    id bigint primary key,
    customer text not null,
    total numeric(12, 2) not null
);

insert into orders (id, customer, total) values
    (1, 'Acme Corp', 250.00),
    (2, 'Northwind Traders', 1490.50);
