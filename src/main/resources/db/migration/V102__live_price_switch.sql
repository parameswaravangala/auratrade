-- Live prices on or off, changed by an owner while the server runs. History as for every setting.
insert into workspace_config_revision(scope,revision,settings,actor,reason) values
('live-prices',1,'{"enabled":true}','system','Live prices follow the server setting');
