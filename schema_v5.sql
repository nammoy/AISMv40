-- AI-ShieldMe Private Vault - SQLite schema (Room database version 5)
-- Generated from app/schemas/.../AppDatabase/5.json + VaultSchemaExtras.kt + VaultEnums.kt
-- Room identity hash: 30e4e973210b350b53a21b7375338ccd
-- Tables: 58

PRAGMA foreign_keys = ON;

-- =========================================================
-- TABLES AND INDEXES
-- =========================================================

CREATE TABLE IF NOT EXISTS `checkin_ai_summaries` (
    `id` TEXT NOT NULL,
    `created_at` INTEGER NOT NULL,
    `summary_text` TEXT NOT NULL,
    `patient_name` TEXT,
    `clinic_name` TEXT,
    `appointment_type` TEXT,
    `reason_for_visit` TEXT,
    `device_label` TEXT,
    PRIMARY KEY(`id`)
);

CREATE TABLE IF NOT EXISTS `individual_user` (
    `user_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `external_user_uuid` TEXT,
    `first_name` TEXT NOT NULL,
    `middle_name` TEXT,
    `last_name` TEXT NOT NULL,
    `date_of_birth` TEXT,
    `gender_code` TEXT,
    `created_at` TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_individual_user_external_user_uuid` ON `individual_user` (`external_user_uuid`);
CREATE INDEX IF NOT EXISTS `idx_user_name` ON `individual_user` (`last_name`, `first_name`);

CREATE TABLE IF NOT EXISTS `user_contact_method` (
    `contact_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `user_id` INTEGER NOT NULL,
    `contact_type` TEXT NOT NULL,
    `contact_value` TEXT NOT NULL,
    `is_primary` INTEGER NOT NULL DEFAULT 0,
    `verified_at` TEXT,
    FOREIGN KEY(`user_id`) REFERENCES `individual_user`(`user_id`) ON UPDATE NO ACTION ON DELETE CASCADE
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_user_contact_method_user_id_contact_type_contact_value` ON `user_contact_method` (`user_id`, `contact_type`, `contact_value`);

CREATE TABLE IF NOT EXISTS `user_address` (
    `address_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `user_id` INTEGER NOT NULL,
    `address_type` TEXT NOT NULL,
    `line1` TEXT NOT NULL,
    `line2` TEXT,
    `city` TEXT NOT NULL,
    `state_region` TEXT,
    `postal_code` TEXT,
    `country_code` TEXT NOT NULL DEFAULT 'US',
    `is_primary` INTEGER NOT NULL DEFAULT 0,
    FOREIGN KEY(`user_id`) REFERENCES `individual_user`(`user_id`) ON UPDATE NO ACTION ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS `index_user_address_user_id` ON `user_address` (`user_id`);

CREATE TABLE IF NOT EXISTS `organization` (
    `organization_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `organization_name` TEXT NOT NULL,
    `organization_type` TEXT NOT NULL,
    `tax_id` TEXT,
    `website` TEXT
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_organization_organization_name_organization_type` ON `organization` (`organization_name`, `organization_type`);

CREATE TABLE IF NOT EXISTS `vendor_connection` (
    `connection_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `user_id` INTEGER NOT NULL,
    `organization_id` INTEGER NOT NULL,
    `connection_type` TEXT NOT NULL,
    `external_account_id` TEXT,
    `consent_status` TEXT NOT NULL DEFAULT 'PENDING',
    `consent_granted_at` TEXT,
    `consent_revoked_at` TEXT,
    FOREIGN KEY(`user_id`) REFERENCES `individual_user`(`user_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
    FOREIGN KEY(`organization_id`) REFERENCES `organization`(`organization_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_vendor_connection_user_id_organization_id_connection_type_external_account_id` ON `vendor_connection` (`user_id`, `organization_id`, `connection_type`, `external_account_id`);
CREATE INDEX IF NOT EXISTS `index_vendor_connection_organization_id` ON `vendor_connection` (`organization_id`);

CREATE TABLE IF NOT EXISTS `consent_rule` (
    `consent_rule_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `user_id` INTEGER NOT NULL,
    `domain_name` TEXT NOT NULL,
    `data_category` TEXT NOT NULL,
    `allow_share` INTEGER NOT NULL DEFAULT 0,
    `minimum_required_only` INTEGER NOT NULL DEFAULT 1,
    `rule_notes` TEXT,
    `effective_from` TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `effective_to` TEXT,
    FOREIGN KEY(`user_id`) REFERENCES `individual_user`(`user_id`) ON UPDATE NO ACTION ON DELETE CASCADE
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_consent_rule_user_id_domain_name_data_category_effective_from` ON `consent_rule` (`user_id`, `domain_name`, `data_category`, `effective_from`);

CREATE TABLE IF NOT EXISTS `user_domain_record_link` (
    `user_domain_record_link_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `user_id` INTEGER NOT NULL,
    `domain_name` TEXT NOT NULL,
    `table_name` TEXT NOT NULL,
    `record_id` INTEGER NOT NULL,
    `linked_at` TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY(`user_id`) REFERENCES `individual_user`(`user_id`) ON UPDATE NO ACTION ON DELETE CASCADE
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_user_domain_record_link_user_id_domain_name_table_name_record_id` ON `user_domain_record_link` (`user_id`, `domain_name`, `table_name`, `record_id`);

CREATE TABLE IF NOT EXISTS `ai_request_log` (
    `ai_request_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `user_id` INTEGER NOT NULL,
    `organization_id` INTEGER,
    `request_domain` TEXT NOT NULL,
    `requested_data` TEXT NOT NULL,
    `ai_decision` TEXT NOT NULL,
    `decision_reason` TEXT,
    `created_at` TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY(`user_id`) REFERENCES `individual_user`(`user_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
    FOREIGN KEY(`organization_id`) REFERENCES `organization`(`organization_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE INDEX IF NOT EXISTS `idx_ai_request_user_date` ON `ai_request_log` (`user_id`, `created_at`);
CREATE INDEX IF NOT EXISTS `index_ai_request_log_organization_id` ON `ai_request_log` (`organization_id`);

CREATE TABLE IF NOT EXISTS `reservation` (
    `reservation_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `user_id` INTEGER NOT NULL,
    `organization_id` INTEGER,
    `reservation_type` TEXT NOT NULL,
    `confirmation_number` TEXT,
    `start_time` TEXT NOT NULL,
    `end_time` TEXT,
    `reservation_status` TEXT NOT NULL DEFAULT 'BOOKED',
    `notes` TEXT,
    FOREIGN KEY(`user_id`) REFERENCES `individual_user`(`user_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
    FOREIGN KEY(`organization_id`) REFERENCES `organization`(`organization_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_reservation_organization_id_confirmation_number` ON `reservation` (`organization_id`, `confirmation_number`);
CREATE INDEX IF NOT EXISTS `idx_reservation_user_time` ON `reservation` (`user_id`, `start_time`);

CREATE TABLE IF NOT EXISTS `reservation_participant` (
    `reservation_participant_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `reservation_id` INTEGER NOT NULL,
    `user_id` INTEGER,
    `participant_name` TEXT,
    `participant_role` TEXT NOT NULL DEFAULT 'GUEST',
    FOREIGN KEY(`reservation_id`) REFERENCES `reservation`(`reservation_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
    FOREIGN KEY(`user_id`) REFERENCES `individual_user`(`user_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE INDEX IF NOT EXISTS `index_reservation_participant_reservation_id` ON `reservation_participant` (`reservation_id`);
CREATE INDEX IF NOT EXISTS `index_reservation_participant_user_id` ON `reservation_participant` (`user_id`);

CREATE TABLE IF NOT EXISTS `doctor` (
    `doctor_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `organization_id` INTEGER,
    `first_name` TEXT NOT NULL,
    `last_name` TEXT NOT NULL,
    `specialty` TEXT,
    `npi_number` TEXT,
    `phone` TEXT,
    `email` TEXT,
    FOREIGN KEY(`organization_id`) REFERENCES `organization`(`organization_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_doctor_npi_number` ON `doctor` (`npi_number`);
CREATE INDEX IF NOT EXISTS `index_doctor_organization_id` ON `doctor` (`organization_id`);

CREATE TABLE IF NOT EXISTS `user_doctor_relationship` (
    `user_doctor_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `user_id` INTEGER NOT NULL,
    `doctor_id` INTEGER NOT NULL,
    `relationship_type` TEXT NOT NULL,
    `active_from` TEXT,
    `active_to` TEXT,
    `is_primary` INTEGER NOT NULL DEFAULT 0,
    FOREIGN KEY(`user_id`) REFERENCES `individual_user`(`user_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
    FOREIGN KEY(`doctor_id`) REFERENCES `doctor`(`doctor_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_user_doctor_relationship_user_id_doctor_id_relationship_type` ON `user_doctor_relationship` (`user_id`, `doctor_id`, `relationship_type`);
CREATE INDEX IF NOT EXISTS `index_user_doctor_relationship_doctor_id` ON `user_doctor_relationship` (`doctor_id`);

CREATE TABLE IF NOT EXISTS `doctor_visit` (
    `visit_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `user_id` INTEGER NOT NULL,
    `doctor_id` INTEGER NOT NULL,
    `reservation_id` INTEGER,
    `visit_date` TEXT NOT NULL,
    `reason_for_visit` TEXT,
    `diagnosis_summary` TEXT,
    `treatment_summary` TEXT,
    `follow_up_required` INTEGER NOT NULL DEFAULT 0,
    FOREIGN KEY(`user_id`) REFERENCES `individual_user`(`user_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
    FOREIGN KEY(`doctor_id`) REFERENCES `doctor`(`doctor_id`) ON UPDATE NO ACTION ON DELETE NO ACTION,
    FOREIGN KEY(`reservation_id`) REFERENCES `reservation`(`reservation_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE INDEX IF NOT EXISTS `idx_doctor_visit_user_date` ON `doctor_visit` (`user_id`, `visit_date`);
CREATE INDEX IF NOT EXISTS `index_doctor_visit_doctor_id` ON `doctor_visit` (`doctor_id`);
CREATE INDEX IF NOT EXISTS `index_doctor_visit_reservation_id` ON `doctor_visit` (`reservation_id`);

CREATE TABLE IF NOT EXISTS `health_condition` (
    `condition_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `user_id` INTEGER NOT NULL,
    `condition_name` TEXT NOT NULL,
    `diagnosis_date` TEXT,
    `status` TEXT NOT NULL DEFAULT 'ACTIVE',
    `notes` TEXT,
    FOREIGN KEY(`user_id`) REFERENCES `individual_user`(`user_id`) ON UPDATE NO ACTION ON DELETE CASCADE
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_health_condition_user_id_condition_name_diagnosis_date` ON `health_condition` (`user_id`, `condition_name`, `diagnosis_date`);
CREATE INDEX IF NOT EXISTS `idx_health_condition_user` ON `health_condition` (`user_id`, `condition_name`);

CREATE TABLE IF NOT EXISTS `medication` (
    `medication_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `medication_name` TEXT NOT NULL,
    `generic_name` TEXT,
    `drug_code` TEXT
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_medication_medication_name_generic_name` ON `medication` (`medication_name`, `generic_name`);

CREATE TABLE IF NOT EXISTS `user_medication` (
    `user_medication_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `user_id` INTEGER NOT NULL,
    `medication_id` INTEGER NOT NULL,
    `dose` TEXT,
    `frequency` TEXT,
    `start_date` TEXT,
    `end_date` TEXT,
    `prescribing_doctor_id` INTEGER,
    `status` TEXT NOT NULL DEFAULT 'ACTIVE',
    FOREIGN KEY(`user_id`) REFERENCES `individual_user`(`user_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
    FOREIGN KEY(`medication_id`) REFERENCES `medication`(`medication_id`) ON UPDATE NO ACTION ON DELETE NO ACTION,
    FOREIGN KEY(`prescribing_doctor_id`) REFERENCES `doctor`(`doctor_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE INDEX IF NOT EXISTS `index_user_medication_user_id` ON `user_medication` (`user_id`);
CREATE INDEX IF NOT EXISTS `index_user_medication_medication_id` ON `user_medication` (`medication_id`);
CREATE INDEX IF NOT EXISTS `index_user_medication_prescribing_doctor_id` ON `user_medication` (`prescribing_doctor_id`);

CREATE TABLE IF NOT EXISTS `allergy` (
    `allergy_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `user_id` INTEGER NOT NULL,
    `allergen` TEXT NOT NULL,
    `reaction` TEXT,
    `severity` TEXT,
    `recorded_date` TEXT,
    FOREIGN KEY(`user_id`) REFERENCES `individual_user`(`user_id`) ON UPDATE NO ACTION ON DELETE CASCADE
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_allergy_user_id_allergen` ON `allergy` (`user_id`, `allergen`);

CREATE TABLE IF NOT EXISTS `vital_sign` (
    `vital_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `user_id` INTEGER NOT NULL,
    `measured_at` TEXT NOT NULL,
    `vital_type` TEXT NOT NULL,
    `value_numeric` REAL,
    `value_text` TEXT,
    `unit` TEXT,
    `source` TEXT,
    FOREIGN KEY(`user_id`) REFERENCES `individual_user`(`user_id`) ON UPDATE NO ACTION ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS `idx_vital_user_time` ON `vital_sign` (`user_id`, `measured_at`);

CREATE TABLE IF NOT EXISTS `fhir_resource_type` (
    `fhir_resource_type_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `resource_type` TEXT NOT NULL
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_fhir_resource_type_resource_type` ON `fhir_resource_type` (`resource_type`);

CREATE TABLE IF NOT EXISTS `fhir_resource` (
    `fhir_resource_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `user_id` INTEGER NOT NULL,
    `fhir_resource_type_id` INTEGER NOT NULL,
    `source_organization_id` INTEGER,
    `fhir_id` TEXT,
    `version_id` TEXT,
    `last_updated` TEXT,
    `resource_json` TEXT NOT NULL,
    FOREIGN KEY(`user_id`) REFERENCES `individual_user`(`user_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
    FOREIGN KEY(`fhir_resource_type_id`) REFERENCES `fhir_resource_type`(`fhir_resource_type_id`) ON UPDATE NO ACTION ON DELETE NO ACTION,
    FOREIGN KEY(`source_organization_id`) REFERENCES `organization`(`organization_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_fhir_resource_source_organization_id_fhir_resource_type_id_fhir_id_version_id` ON `fhir_resource` (`source_organization_id`, `fhir_resource_type_id`, `fhir_id`, `version_id`);
CREATE INDEX IF NOT EXISTS `idx_fhir_user_type` ON `fhir_resource` (`user_id`, `fhir_resource_type_id`);
CREATE INDEX IF NOT EXISTS `index_fhir_resource_fhir_resource_type_id` ON `fhir_resource` (`fhir_resource_type_id`);

CREATE TABLE IF NOT EXISTS `fhir_resource_link` (
    `fhir_resource_link_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `fhir_resource_id` INTEGER NOT NULL,
    `local_table_name` TEXT NOT NULL,
    `local_record_id` INTEGER NOT NULL,
    `link_type` TEXT NOT NULL,
    FOREIGN KEY(`fhir_resource_id`) REFERENCES `fhir_resource`(`fhir_resource_id`) ON UPDATE NO ACTION ON DELETE CASCADE
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_fhir_resource_link_fhir_resource_id_local_table_name_local_record_id_link_type` ON `fhir_resource_link` (`fhir_resource_id`, `local_table_name`, `local_record_id`, `link_type`);

CREATE TABLE IF NOT EXISTS `purchase_order` (
    `purchase_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `user_id` INTEGER NOT NULL,
    `organization_id` INTEGER,
    `purchase_date` TEXT NOT NULL,
    `order_number` TEXT,
    `purchase_status` TEXT NOT NULL DEFAULT 'COMPLETED',
    `currency_code` TEXT NOT NULL DEFAULT 'USD',
    `subtotal_amount` REAL NOT NULL DEFAULT 0,
    `tax_amount` REAL NOT NULL DEFAULT 0,
    `total_amount` REAL NOT NULL DEFAULT 0,
    FOREIGN KEY(`user_id`) REFERENCES `individual_user`(`user_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
    FOREIGN KEY(`organization_id`) REFERENCES `organization`(`organization_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_purchase_order_organization_id_order_number` ON `purchase_order` (`organization_id`, `order_number`);
CREATE INDEX IF NOT EXISTS `idx_purchase_user_date` ON `purchase_order` (`user_id`, `purchase_date`);

CREATE TABLE IF NOT EXISTS `product_catalog` (
    `product_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `organization_id` INTEGER,
    `sku` TEXT,
    `product_name` TEXT NOT NULL,
    `product_category` TEXT,
    `upc_code` TEXT,
    FOREIGN KEY(`organization_id`) REFERENCES `organization`(`organization_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_product_catalog_organization_id_sku` ON `product_catalog` (`organization_id`, `sku`);

CREATE TABLE IF NOT EXISTS `purchase_line_item` (
    `purchase_line_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `purchase_id` INTEGER NOT NULL,
    `product_id` INTEGER,
    `item_description` TEXT NOT NULL,
    `quantity` REAL NOT NULL DEFAULT 1,
    `unit_price` REAL NOT NULL DEFAULT 0,
    `line_total` REAL NOT NULL DEFAULT 0,
    FOREIGN KEY(`purchase_id`) REFERENCES `purchase_order`(`purchase_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
    FOREIGN KEY(`product_id`) REFERENCES `product_catalog`(`product_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE INDEX IF NOT EXISTS `index_purchase_line_item_purchase_id` ON `purchase_line_item` (`purchase_id`);
CREATE INDEX IF NOT EXISTS `index_purchase_line_item_product_id` ON `purchase_line_item` (`product_id`);

CREATE TABLE IF NOT EXISTS `retail_profile` (
    `retail_profile_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `user_id` INTEGER NOT NULL,
    `organization_id` INTEGER NOT NULL,
    `loyalty_number` TEXT,
    `membership_level` TEXT,
    `preferred_store_location` TEXT,
    FOREIGN KEY(`user_id`) REFERENCES `individual_user`(`user_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
    FOREIGN KEY(`organization_id`) REFERENCES `organization`(`organization_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_retail_profile_user_id_organization_id_loyalty_number` ON `retail_profile` (`user_id`, `organization_id`, `loyalty_number`);
CREATE INDEX IF NOT EXISTS `index_retail_profile_organization_id` ON `retail_profile` (`organization_id`);

CREATE TABLE IF NOT EXISTS `retail_preference` (
    `retail_preference_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `retail_profile_id` INTEGER NOT NULL,
    `preference_name` TEXT NOT NULL,
    `preference_value` TEXT NOT NULL,
    FOREIGN KEY(`retail_profile_id`) REFERENCES `retail_profile`(`retail_profile_id`) ON UPDATE NO ACTION ON DELETE CASCADE
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_retail_preference_retail_profile_id_preference_name` ON `retail_preference` (`retail_profile_id`, `preference_name`);

CREATE TABLE IF NOT EXISTS `retail_return` (
    `return_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `purchase_line_id` INTEGER NOT NULL,
    `return_date` TEXT NOT NULL,
    `quantity_returned` REAL NOT NULL DEFAULT 1,
    `refund_amount` REAL NOT NULL DEFAULT 0,
    `return_reason` TEXT,
    FOREIGN KEY(`purchase_line_id`) REFERENCES `purchase_line_item`(`purchase_line_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE INDEX IF NOT EXISTS `index_retail_return_purchase_line_id` ON `retail_return` (`purchase_line_id`);

CREATE TABLE IF NOT EXISTS `bank_account` (
    `bank_account_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `user_id` INTEGER NOT NULL,
    `organization_id` INTEGER NOT NULL,
    `account_type` TEXT NOT NULL,
    `account_name` TEXT,
    `masked_account_number` TEXT NOT NULL,
    `currency_code` TEXT NOT NULL DEFAULT 'USD',
    `opened_date` TEXT,
    `closed_date` TEXT,
    FOREIGN KEY(`user_id`) REFERENCES `individual_user`(`user_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
    FOREIGN KEY(`organization_id`) REFERENCES `organization`(`organization_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_bank_account_user_id_organization_id_masked_account_number` ON `bank_account` (`user_id`, `organization_id`, `masked_account_number`);
CREATE INDEX IF NOT EXISTS `index_bank_account_organization_id` ON `bank_account` (`organization_id`);

CREATE TABLE IF NOT EXISTS `banking_transaction` (
    `banking_transaction_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `bank_account_id` INTEGER NOT NULL,
    `transaction_date` TEXT NOT NULL,
    `posted_date` TEXT,
    `transaction_type` TEXT NOT NULL,
    `description` TEXT NOT NULL,
    `amount` REAL NOT NULL,
    `currency_code` TEXT NOT NULL DEFAULT 'USD',
    `merchant_name` TEXT,
    `external_transaction_id` TEXT,
    FOREIGN KEY(`bank_account_id`) REFERENCES `bank_account`(`bank_account_id`) ON UPDATE NO ACTION ON DELETE CASCADE
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_banking_transaction_bank_account_id_external_transaction_id` ON `banking_transaction` (`bank_account_id`, `external_transaction_id`);
CREATE INDEX IF NOT EXISTS `idx_bank_txn_account_date` ON `banking_transaction` (`bank_account_id`, `transaction_date`);

CREATE TABLE IF NOT EXISTS `qbo_company` (
    `qbo_company_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `user_id` INTEGER NOT NULL,
    `organization_id` INTEGER,
    `realm_id` TEXT NOT NULL,
    `company_name` TEXT NOT NULL,
    `base_currency_code` TEXT NOT NULL DEFAULT 'USD',
    `connected_at` TEXT,
    FOREIGN KEY(`user_id`) REFERENCES `individual_user`(`user_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
    FOREIGN KEY(`organization_id`) REFERENCES `organization`(`organization_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_qbo_company_realm_id` ON `qbo_company` (`realm_id`);
CREATE INDEX IF NOT EXISTS `index_qbo_company_user_id` ON `qbo_company` (`user_id`);
CREATE INDEX IF NOT EXISTS `index_qbo_company_organization_id` ON `qbo_company` (`organization_id`);

CREATE TABLE IF NOT EXISTS `qbo_account` (
    `qbo_account_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `qbo_company_id` INTEGER NOT NULL,
    `qbo_external_id` TEXT NOT NULL,
    `account_name` TEXT NOT NULL,
    `account_type` TEXT NOT NULL,
    `account_subtype` TEXT,
    `active` INTEGER NOT NULL DEFAULT 1,
    FOREIGN KEY(`qbo_company_id`) REFERENCES `qbo_company`(`qbo_company_id`) ON UPDATE NO ACTION ON DELETE CASCADE
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_qbo_account_qbo_company_id_qbo_external_id` ON `qbo_account` (`qbo_company_id`, `qbo_external_id`);

CREATE TABLE IF NOT EXISTS `qbo_customer` (
    `qbo_customer_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `qbo_company_id` INTEGER NOT NULL,
    `qbo_external_id` TEXT NOT NULL,
    `display_name` TEXT NOT NULL,
    `email` TEXT,
    `phone` TEXT,
    `active` INTEGER NOT NULL DEFAULT 1,
    FOREIGN KEY(`qbo_company_id`) REFERENCES `qbo_company`(`qbo_company_id`) ON UPDATE NO ACTION ON DELETE CASCADE
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_qbo_customer_qbo_company_id_qbo_external_id` ON `qbo_customer` (`qbo_company_id`, `qbo_external_id`);

CREATE TABLE IF NOT EXISTS `qbo_vendor` (
    `qbo_vendor_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `qbo_company_id` INTEGER NOT NULL,
    `qbo_external_id` TEXT NOT NULL,
    `display_name` TEXT NOT NULL,
    `email` TEXT,
    `phone` TEXT,
    `active` INTEGER NOT NULL DEFAULT 1,
    FOREIGN KEY(`qbo_company_id`) REFERENCES `qbo_company`(`qbo_company_id`) ON UPDATE NO ACTION ON DELETE CASCADE
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_qbo_vendor_qbo_company_id_qbo_external_id` ON `qbo_vendor` (`qbo_company_id`, `qbo_external_id`);

CREATE TABLE IF NOT EXISTS `qbo_transaction` (
    `qbo_transaction_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `qbo_company_id` INTEGER NOT NULL,
    `qbo_external_id` TEXT NOT NULL,
    `transaction_type` TEXT NOT NULL,
    `transaction_date` TEXT NOT NULL,
    `due_date` TEXT,
    `total_amount` REAL NOT NULL DEFAULT 0,
    `currency_code` TEXT NOT NULL DEFAULT 'USD',
    `qbo_customer_id` INTEGER,
    `qbo_vendor_id` INTEGER,
    FOREIGN KEY(`qbo_company_id`) REFERENCES `qbo_company`(`qbo_company_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
    FOREIGN KEY(`qbo_customer_id`) REFERENCES `qbo_customer`(`qbo_customer_id`) ON UPDATE NO ACTION ON DELETE NO ACTION,
    FOREIGN KEY(`qbo_vendor_id`) REFERENCES `qbo_vendor`(`qbo_vendor_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_qbo_transaction_qbo_company_id_qbo_external_id` ON `qbo_transaction` (`qbo_company_id`, `qbo_external_id`);
CREATE INDEX IF NOT EXISTS `idx_qbo_txn_company_date` ON `qbo_transaction` (`qbo_company_id`, `transaction_date`);
CREATE INDEX IF NOT EXISTS `index_qbo_transaction_qbo_customer_id` ON `qbo_transaction` (`qbo_customer_id`);
CREATE INDEX IF NOT EXISTS `index_qbo_transaction_qbo_vendor_id` ON `qbo_transaction` (`qbo_vendor_id`);

CREATE TABLE IF NOT EXISTS `qbo_transaction_line` (
    `qbo_transaction_line_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `qbo_transaction_id` INTEGER NOT NULL,
    `qbo_account_id` INTEGER,
    `line_number` INTEGER NOT NULL,
    `description` TEXT,
    `amount` REAL NOT NULL DEFAULT 0,
    FOREIGN KEY(`qbo_transaction_id`) REFERENCES `qbo_transaction`(`qbo_transaction_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
    FOREIGN KEY(`qbo_account_id`) REFERENCES `qbo_account`(`qbo_account_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_qbo_transaction_line_qbo_transaction_id_line_number` ON `qbo_transaction_line` (`qbo_transaction_id`, `line_number`);
CREATE INDEX IF NOT EXISTS `index_qbo_transaction_line_qbo_account_id` ON `qbo_transaction_line` (`qbo_account_id`);

CREATE TABLE IF NOT EXISTS `credit_karma_profile` (
    `credit_karma_profile_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `user_id` INTEGER NOT NULL,
    `organization_id` INTEGER,
    `external_member_id` TEXT,
    `profile_status` TEXT NOT NULL DEFAULT 'ACTIVE',
    `connected_at` TEXT,
    `last_synced_at` TEXT,
    FOREIGN KEY(`user_id`) REFERENCES `individual_user`(`user_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
    FOREIGN KEY(`organization_id`) REFERENCES `organization`(`organization_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_credit_karma_profile_user_id_organization_id_external_member_id` ON `credit_karma_profile` (`user_id`, `organization_id`, `external_member_id`);
CREATE INDEX IF NOT EXISTS `idx_ck_profile_user` ON `credit_karma_profile` (`user_id`);
CREATE INDEX IF NOT EXISTS `index_credit_karma_profile_organization_id` ON `credit_karma_profile` (`organization_id`);

CREATE TABLE IF NOT EXISTS `credit_bureau` (
    `credit_bureau_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `bureau_name` TEXT NOT NULL
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_credit_bureau_bureau_name` ON `credit_bureau` (`bureau_name`);

CREATE TABLE IF NOT EXISTS `credit_score_model` (
    `credit_score_model_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `model_name` TEXT NOT NULL,
    `model_version` TEXT,
    `score_min` INTEGER,
    `score_max` INTEGER
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_credit_score_model_model_name_model_version` ON `credit_score_model` (`model_name`, `model_version`);

CREATE TABLE IF NOT EXISTS `credit_score_history` (
    `credit_score_history_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `credit_karma_profile_id` INTEGER NOT NULL,
    `credit_bureau_id` INTEGER NOT NULL,
    `credit_score_model_id` INTEGER NOT NULL,
    `score_value` INTEGER NOT NULL,
    `score_date` TEXT NOT NULL,
    `score_band` TEXT,
    `source_reference` TEXT,
    FOREIGN KEY(`credit_karma_profile_id`) REFERENCES `credit_karma_profile`(`credit_karma_profile_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
    FOREIGN KEY(`credit_bureau_id`) REFERENCES `credit_bureau`(`credit_bureau_id`) ON UPDATE NO ACTION ON DELETE NO ACTION,
    FOREIGN KEY(`credit_score_model_id`) REFERENCES `credit_score_model`(`credit_score_model_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_credit_score_history_credit_karma_profile_id_credit_bureau_id_credit_score_model_id_score_date` ON `credit_score_history` (`credit_karma_profile_id`, `credit_bureau_id`, `credit_score_model_id`, `score_date`);
CREATE INDEX IF NOT EXISTS `idx_credit_score_profile_date` ON `credit_score_history` (`credit_karma_profile_id`, `score_date`);
CREATE INDEX IF NOT EXISTS `index_credit_score_history_credit_bureau_id` ON `credit_score_history` (`credit_bureau_id`);
CREATE INDEX IF NOT EXISTS `index_credit_score_history_credit_score_model_id` ON `credit_score_history` (`credit_score_model_id`);

CREATE TABLE IF NOT EXISTS `credit_report_snapshot` (
    `credit_report_snapshot_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `credit_karma_profile_id` INTEGER NOT NULL,
    `credit_bureau_id` INTEGER NOT NULL,
    `report_date` TEXT NOT NULL,
    `report_reference_id` TEXT,
    `raw_report_json` TEXT,
    FOREIGN KEY(`credit_karma_profile_id`) REFERENCES `credit_karma_profile`(`credit_karma_profile_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
    FOREIGN KEY(`credit_bureau_id`) REFERENCES `credit_bureau`(`credit_bureau_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_credit_report_snapshot_credit_karma_profile_id_credit_bureau_id_report_date` ON `credit_report_snapshot` (`credit_karma_profile_id`, `credit_bureau_id`, `report_date`);
CREATE INDEX IF NOT EXISTS `idx_credit_report_profile_date` ON `credit_report_snapshot` (`credit_karma_profile_id`, `report_date`);
CREATE INDEX IF NOT EXISTS `index_credit_report_snapshot_credit_bureau_id` ON `credit_report_snapshot` (`credit_bureau_id`);

CREATE TABLE IF NOT EXISTS `credit_account_type` (
    `credit_account_type_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `account_type_name` TEXT NOT NULL
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_credit_account_type_account_type_name` ON `credit_account_type` (`account_type_name`);

CREATE TABLE IF NOT EXISTS `credit_report_account` (
    `credit_report_account_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `credit_report_snapshot_id` INTEGER NOT NULL,
    `credit_account_type_id` INTEGER NOT NULL,
    `creditor_name` TEXT NOT NULL,
    `masked_account_number` TEXT,
    `account_status` TEXT,
    `opened_date` TEXT,
    `closed_date` TEXT,
    `credit_limit_amount` REAL,
    `balance_amount` REAL,
    `monthly_payment_amount` REAL,
    `last_reported_date` TEXT,
    FOREIGN KEY(`credit_report_snapshot_id`) REFERENCES `credit_report_snapshot`(`credit_report_snapshot_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
    FOREIGN KEY(`credit_account_type_id`) REFERENCES `credit_account_type`(`credit_account_type_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_credit_report_account_credit_report_snapshot_id_creditor_name_masked_account_number` ON `credit_report_account` (`credit_report_snapshot_id`, `creditor_name`, `masked_account_number`);
CREATE INDEX IF NOT EXISTS `idx_credit_account_snapshot` ON `credit_report_account` (`credit_report_snapshot_id`);
CREATE INDEX IF NOT EXISTS `index_credit_report_account_credit_account_type_id` ON `credit_report_account` (`credit_account_type_id`);

CREATE TABLE IF NOT EXISTS `credit_inquiry` (
    `credit_inquiry_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `credit_report_snapshot_id` INTEGER NOT NULL,
    `inquiry_date` TEXT NOT NULL,
    `inquiry_type` TEXT NOT NULL,
    `requester_name` TEXT NOT NULL,
    `purpose` TEXT,
    FOREIGN KEY(`credit_report_snapshot_id`) REFERENCES `credit_report_snapshot`(`credit_report_snapshot_id`) ON UPDATE NO ACTION ON DELETE CASCADE
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_credit_inquiry_credit_report_snapshot_id_inquiry_date_inquiry_type_requester_name` ON `credit_inquiry` (`credit_report_snapshot_id`, `inquiry_date`, `inquiry_type`, `requester_name`);
CREATE INDEX IF NOT EXISTS `idx_credit_inquiry_snapshot_date` ON `credit_inquiry` (`credit_report_snapshot_id`, `inquiry_date`);

CREATE TABLE IF NOT EXISTS `credit_factor` (
    `credit_factor_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `factor_name` TEXT NOT NULL,
    `factor_description` TEXT
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_credit_factor_factor_name` ON `credit_factor` (`factor_name`);

CREATE TABLE IF NOT EXISTS `credit_score_factor_result` (
    `credit_score_factor_result_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `credit_score_history_id` INTEGER NOT NULL,
    `credit_factor_id` INTEGER NOT NULL,
    `factor_rating` TEXT,
    `factor_value` TEXT,
    FOREIGN KEY(`credit_score_history_id`) REFERENCES `credit_score_history`(`credit_score_history_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
    FOREIGN KEY(`credit_factor_id`) REFERENCES `credit_factor`(`credit_factor_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_credit_score_factor_result_credit_score_history_id_credit_factor_id` ON `credit_score_factor_result` (`credit_score_history_id`, `credit_factor_id`);
CREATE INDEX IF NOT EXISTS `index_credit_score_factor_result_credit_factor_id` ON `credit_score_factor_result` (`credit_factor_id`);

CREATE TABLE IF NOT EXISTS `credit_recommendation` (
    `credit_recommendation_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `credit_karma_profile_id` INTEGER NOT NULL,
    `recommendation_type` TEXT NOT NULL,
    `provider_name` TEXT,
    `recommendation_title` TEXT NOT NULL,
    `recommendation_reason` TEXT,
    `offer_reference_id` TEXT,
    `created_at` TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `expires_at` TEXT,
    FOREIGN KEY(`credit_karma_profile_id`) REFERENCES `credit_karma_profile`(`credit_karma_profile_id`) ON UPDATE NO ACTION ON DELETE CASCADE
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_credit_recommendation_credit_karma_profile_id_recommendation_type_offer_reference_id` ON `credit_recommendation` (`credit_karma_profile_id`, `recommendation_type`, `offer_reference_id`);

CREATE TABLE IF NOT EXISTS `insurance_provider` (
    `insurance_provider_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `organization_id` INTEGER,
    `provider_name` TEXT NOT NULL,
    `provider_type` TEXT NOT NULL,
    `naic_number` TEXT,
    `phone` TEXT,
    `website` TEXT,
    FOREIGN KEY(`organization_id`) REFERENCES `organization`(`organization_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_insurance_provider_provider_name_provider_type_naic_number` ON `insurance_provider` (`provider_name`, `provider_type`, `naic_number`);
CREATE INDEX IF NOT EXISTS `index_insurance_provider_organization_id` ON `insurance_provider` (`organization_id`);

CREATE TABLE IF NOT EXISTS `insurance_policy_type` (
    `insurance_policy_type_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `policy_type_name` TEXT NOT NULL,
    `policy_type_description` TEXT
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_insurance_policy_type_policy_type_name` ON `insurance_policy_type` (`policy_type_name`);

CREATE TABLE IF NOT EXISTS `insurance_plan` (
    `insurance_plan_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `insurance_provider_id` INTEGER NOT NULL,
    `insurance_policy_type_id` INTEGER NOT NULL,
    `plan_name` TEXT NOT NULL,
    `plan_code` TEXT,
    `network_type` TEXT,
    `metal_level` TEXT,
    FOREIGN KEY(`insurance_provider_id`) REFERENCES `insurance_provider`(`insurance_provider_id`) ON UPDATE NO ACTION ON DELETE NO ACTION,
    FOREIGN KEY(`insurance_policy_type_id`) REFERENCES `insurance_policy_type`(`insurance_policy_type_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_insurance_plan_insurance_provider_id_plan_name_plan_code` ON `insurance_plan` (`insurance_provider_id`, `plan_name`, `plan_code`);
CREATE INDEX IF NOT EXISTS `index_insurance_plan_insurance_policy_type_id` ON `insurance_plan` (`insurance_policy_type_id`);

CREATE TABLE IF NOT EXISTS `insurance_policy` (
    `insurance_policy_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `user_id` INTEGER NOT NULL,
    `insurance_plan_id` INTEGER NOT NULL,
    `policy_number` TEXT NOT NULL,
    `group_number` TEXT,
    `policy_status` TEXT NOT NULL DEFAULT 'ACTIVE',
    `coverage_start_date` TEXT NOT NULL,
    `coverage_end_date` TEXT,
    `primary_insured_user_id` INTEGER,
    `payer_organization_id` INTEGER,
    FOREIGN KEY(`user_id`) REFERENCES `individual_user`(`user_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
    FOREIGN KEY(`insurance_plan_id`) REFERENCES `insurance_plan`(`insurance_plan_id`) ON UPDATE NO ACTION ON DELETE NO ACTION,
    FOREIGN KEY(`primary_insured_user_id`) REFERENCES `individual_user`(`user_id`) ON UPDATE NO ACTION ON DELETE NO ACTION,
    FOREIGN KEY(`payer_organization_id`) REFERENCES `organization`(`organization_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_insurance_policy_user_id_insurance_plan_id_policy_number` ON `insurance_policy` (`user_id`, `insurance_plan_id`, `policy_number`);
CREATE INDEX IF NOT EXISTS `idx_ins_policy_user` ON `insurance_policy` (`user_id`, `policy_status`);
CREATE INDEX IF NOT EXISTS `index_insurance_policy_insurance_plan_id` ON `insurance_policy` (`insurance_plan_id`);
CREATE INDEX IF NOT EXISTS `index_insurance_policy_primary_insured_user_id` ON `insurance_policy` (`primary_insured_user_id`);
CREATE INDEX IF NOT EXISTS `index_insurance_policy_payer_organization_id` ON `insurance_policy` (`payer_organization_id`);

CREATE TABLE IF NOT EXISTS `insurance_member` (
    `insurance_member_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `insurance_policy_id` INTEGER NOT NULL,
    `user_id` INTEGER,
    `member_name` TEXT,
    `member_id_number` TEXT,
    `relationship_to_primary` TEXT,
    `effective_from` TEXT,
    `effective_to` TEXT,
    FOREIGN KEY(`insurance_policy_id`) REFERENCES `insurance_policy`(`insurance_policy_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
    FOREIGN KEY(`user_id`) REFERENCES `individual_user`(`user_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_insurance_member_insurance_policy_id_member_id_number` ON `insurance_member` (`insurance_policy_id`, `member_id_number`);
CREATE INDEX IF NOT EXISTS `idx_ins_member_policy` ON `insurance_member` (`insurance_policy_id`);
CREATE INDEX IF NOT EXISTS `index_insurance_member_user_id` ON `insurance_member` (`user_id`);

CREATE TABLE IF NOT EXISTS `insurance_coverage_category` (
    `insurance_coverage_category_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `category_name` TEXT NOT NULL,
    `category_description` TEXT
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_insurance_coverage_category_category_name` ON `insurance_coverage_category` (`category_name`);

CREATE TABLE IF NOT EXISTS `insurance_policy_coverage` (
    `insurance_policy_coverage_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `insurance_policy_id` INTEGER NOT NULL,
    `insurance_coverage_category_id` INTEGER NOT NULL,
    `coverage_name` TEXT NOT NULL,
    `coverage_limit_amount` REAL,
    `deductible_amount` REAL,
    `copay_amount` REAL,
    `coinsurance_percent` REAL,
    `out_of_pocket_max_amount` REAL,
    `currency_code` TEXT NOT NULL DEFAULT 'USD',
    `notes` TEXT,
    FOREIGN KEY(`insurance_policy_id`) REFERENCES `insurance_policy`(`insurance_policy_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
    FOREIGN KEY(`insurance_coverage_category_id`) REFERENCES `insurance_coverage_category`(`insurance_coverage_category_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_insurance_policy_coverage_insurance_policy_id_insurance_coverage_category_id_coverage_name` ON `insurance_policy_coverage` (`insurance_policy_id`, `insurance_coverage_category_id`, `coverage_name`);
CREATE INDEX IF NOT EXISTS `index_insurance_policy_coverage_insurance_coverage_category_id` ON `insurance_policy_coverage` (`insurance_coverage_category_id`);

CREATE TABLE IF NOT EXISTS `insurance_premium` (
    `insurance_premium_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `insurance_policy_id` INTEGER NOT NULL,
    `billing_period_start` TEXT NOT NULL,
    `billing_period_end` TEXT NOT NULL,
    `premium_amount` REAL NOT NULL,
    `currency_code` TEXT NOT NULL DEFAULT 'USD',
    `payment_due_date` TEXT,
    `payment_status` TEXT NOT NULL DEFAULT 'DUE',
    `bank_transaction_id` INTEGER,
    `qbo_transaction_id` INTEGER,
    FOREIGN KEY(`insurance_policy_id`) REFERENCES `insurance_policy`(`insurance_policy_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
    FOREIGN KEY(`bank_transaction_id`) REFERENCES `banking_transaction`(`banking_transaction_id`) ON UPDATE NO ACTION ON DELETE NO ACTION,
    FOREIGN KEY(`qbo_transaction_id`) REFERENCES `qbo_transaction`(`qbo_transaction_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_insurance_premium_insurance_policy_id_billing_period_start_billing_period_end` ON `insurance_premium` (`insurance_policy_id`, `billing_period_start`, `billing_period_end`);
CREATE INDEX IF NOT EXISTS `idx_ins_premium_policy_due` ON `insurance_premium` (`insurance_policy_id`, `payment_due_date`);
CREATE INDEX IF NOT EXISTS `index_insurance_premium_bank_transaction_id` ON `insurance_premium` (`bank_transaction_id`);
CREATE INDEX IF NOT EXISTS `index_insurance_premium_qbo_transaction_id` ON `insurance_premium` (`qbo_transaction_id`);

CREATE TABLE IF NOT EXISTS `insurance_claim` (
    `insurance_claim_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `insurance_policy_id` INTEGER NOT NULL,
    `insurance_member_id` INTEGER,
    `claim_number` TEXT NOT NULL,
    `claim_type` TEXT NOT NULL,
    `service_date` TEXT,
    `filed_date` TEXT,
    `claim_status` TEXT NOT NULL DEFAULT 'SUBMITTED',
    `provider_organization_id` INTEGER,
    `doctor_id` INTEGER,
    `billed_amount` REAL DEFAULT 0,
    `allowed_amount` REAL DEFAULT 0,
    `paid_amount` REAL DEFAULT 0,
    `patient_responsibility_amount` REAL DEFAULT 0,
    `currency_code` TEXT NOT NULL DEFAULT 'USD',
    `fhir_resource_id` INTEGER,
    FOREIGN KEY(`insurance_policy_id`) REFERENCES `insurance_policy`(`insurance_policy_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
    FOREIGN KEY(`insurance_member_id`) REFERENCES `insurance_member`(`insurance_member_id`) ON UPDATE NO ACTION ON DELETE NO ACTION,
    FOREIGN KEY(`provider_organization_id`) REFERENCES `organization`(`organization_id`) ON UPDATE NO ACTION ON DELETE NO ACTION,
    FOREIGN KEY(`doctor_id`) REFERENCES `doctor`(`doctor_id`) ON UPDATE NO ACTION ON DELETE NO ACTION,
    FOREIGN KEY(`fhir_resource_id`) REFERENCES `fhir_resource`(`fhir_resource_id`) ON UPDATE NO ACTION ON DELETE NO ACTION
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_insurance_claim_insurance_policy_id_claim_number` ON `insurance_claim` (`insurance_policy_id`, `claim_number`);
CREATE INDEX IF NOT EXISTS `idx_ins_claim_policy_date` ON `insurance_claim` (`insurance_policy_id`, `service_date`);
CREATE INDEX IF NOT EXISTS `index_insurance_claim_insurance_member_id` ON `insurance_claim` (`insurance_member_id`);
CREATE INDEX IF NOT EXISTS `index_insurance_claim_provider_organization_id` ON `insurance_claim` (`provider_organization_id`);
CREATE INDEX IF NOT EXISTS `index_insurance_claim_doctor_id` ON `insurance_claim` (`doctor_id`);
CREATE INDEX IF NOT EXISTS `index_insurance_claim_fhir_resource_id` ON `insurance_claim` (`fhir_resource_id`);

CREATE TABLE IF NOT EXISTS `insurance_claim_line` (
    `insurance_claim_line_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `insurance_claim_id` INTEGER NOT NULL,
    `line_number` INTEGER NOT NULL,
    `service_code` TEXT,
    `service_description` TEXT,
    `quantity` REAL DEFAULT 1,
    `billed_amount` REAL DEFAULT 0,
    `allowed_amount` REAL DEFAULT 0,
    `paid_amount` REAL DEFAULT 0,
    `patient_responsibility_amount` REAL DEFAULT 0,
    FOREIGN KEY(`insurance_claim_id`) REFERENCES `insurance_claim`(`insurance_claim_id`) ON UPDATE NO ACTION ON DELETE CASCADE
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_insurance_claim_line_insurance_claim_id_line_number` ON `insurance_claim_line` (`insurance_claim_id`, `line_number`);

CREATE TABLE IF NOT EXISTS `insurance_document` (
    `insurance_document_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `insurance_policy_id` INTEGER,
    `insurance_claim_id` INTEGER,
    `document_type` TEXT NOT NULL,
    `document_title` TEXT NOT NULL,
    `source_uri` TEXT,
    `imported_at` TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY(`insurance_policy_id`) REFERENCES `insurance_policy`(`insurance_policy_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
    FOREIGN KEY(`insurance_claim_id`) REFERENCES `insurance_claim`(`insurance_claim_id`) ON UPDATE NO ACTION ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS `index_insurance_document_insurance_policy_id` ON `insurance_document` (`insurance_policy_id`);
CREATE INDEX IF NOT EXISTS `index_insurance_document_insurance_claim_id` ON `insurance_document` (`insurance_claim_id`);

-- =========================================================
-- CHECK CONSTRAINTS (as BEFORE INSERT / UPDATE triggers)
-- =========================================================

CREATE TRIGGER IF NOT EXISTS chk_user_contact_method_contact_type_ins BEFORE INSERT ON user_contact_method
WHEN NEW.contact_type IS NOT NULL AND NEW.contact_type NOT IN ('EMAIL','PHONE','MOBILE','FAX','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: user_contact_method.contact_type'); END;
CREATE TRIGGER IF NOT EXISTS chk_user_contact_method_contact_type_upd BEFORE UPDATE OF contact_type ON user_contact_method
WHEN NEW.contact_type IS NOT NULL AND NEW.contact_type NOT IN ('EMAIL','PHONE','MOBILE','FAX','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: user_contact_method.contact_type'); END;

CREATE TRIGGER IF NOT EXISTS chk_user_contact_method_is_primary_ins BEFORE INSERT ON user_contact_method
WHEN NEW.is_primary IS NOT NULL AND NEW.is_primary NOT IN (0,1) BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: user_contact_method.is_primary'); END;
CREATE TRIGGER IF NOT EXISTS chk_user_contact_method_is_primary_upd BEFORE UPDATE OF is_primary ON user_contact_method
WHEN NEW.is_primary IS NOT NULL AND NEW.is_primary NOT IN (0,1) BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: user_contact_method.is_primary'); END;

CREATE TRIGGER IF NOT EXISTS chk_user_address_address_type_ins BEFORE INSERT ON user_address
WHEN NEW.address_type IS NOT NULL AND NEW.address_type NOT IN ('HOME','WORK','BILLING','SHIPPING','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: user_address.address_type'); END;
CREATE TRIGGER IF NOT EXISTS chk_user_address_address_type_upd BEFORE UPDATE OF address_type ON user_address
WHEN NEW.address_type IS NOT NULL AND NEW.address_type NOT IN ('HOME','WORK','BILLING','SHIPPING','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: user_address.address_type'); END;

CREATE TRIGGER IF NOT EXISTS chk_user_address_is_primary_ins BEFORE INSERT ON user_address
WHEN NEW.is_primary IS NOT NULL AND NEW.is_primary NOT IN (0,1) BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: user_address.is_primary'); END;
CREATE TRIGGER IF NOT EXISTS chk_user_address_is_primary_upd BEFORE UPDATE OF is_primary ON user_address
WHEN NEW.is_primary IS NOT NULL AND NEW.is_primary NOT IN (0,1) BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: user_address.is_primary'); END;

CREATE TRIGGER IF NOT EXISTS chk_organization_organization_type_ins BEFORE INSERT ON organization
WHEN NEW.organization_type IS NOT NULL AND NEW.organization_type NOT IN ('RETAILER','BANK','HEALTHCARE_PROVIDER','DOCTOR_OFFICE','QBO_COMPANY','CREDIT_BUREAU','CREDIT_MONITORING','INSURANCE_CARRIER','INSURANCE_AGENCY','VENDOR','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: organization.organization_type'); END;
CREATE TRIGGER IF NOT EXISTS chk_organization_organization_type_upd BEFORE UPDATE OF organization_type ON organization
WHEN NEW.organization_type IS NOT NULL AND NEW.organization_type NOT IN ('RETAILER','BANK','HEALTHCARE_PROVIDER','DOCTOR_OFFICE','QBO_COMPANY','CREDIT_BUREAU','CREDIT_MONITORING','INSURANCE_CARRIER','INSURANCE_AGENCY','VENDOR','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: organization.organization_type'); END;

CREATE TRIGGER IF NOT EXISTS chk_vendor_connection_connection_type_ins BEFORE INSERT ON vendor_connection
WHEN NEW.connection_type IS NOT NULL AND NEW.connection_type NOT IN ('API','FHIR','QBO','BANKING','RETAIL','CREDIT_KARMA','INSURANCE','MANUAL','OCR','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: vendor_connection.connection_type'); END;
CREATE TRIGGER IF NOT EXISTS chk_vendor_connection_connection_type_upd BEFORE UPDATE OF connection_type ON vendor_connection
WHEN NEW.connection_type IS NOT NULL AND NEW.connection_type NOT IN ('API','FHIR','QBO','BANKING','RETAIL','CREDIT_KARMA','INSURANCE','MANUAL','OCR','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: vendor_connection.connection_type'); END;

CREATE TRIGGER IF NOT EXISTS chk_vendor_connection_consent_status_ins BEFORE INSERT ON vendor_connection
WHEN NEW.consent_status IS NOT NULL AND NEW.consent_status NOT IN ('PENDING','ACTIVE','REVOKED','EXPIRED') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: vendor_connection.consent_status'); END;
CREATE TRIGGER IF NOT EXISTS chk_vendor_connection_consent_status_upd BEFORE UPDATE OF consent_status ON vendor_connection
WHEN NEW.consent_status IS NOT NULL AND NEW.consent_status NOT IN ('PENDING','ACTIVE','REVOKED','EXPIRED') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: vendor_connection.consent_status'); END;

CREATE TRIGGER IF NOT EXISTS chk_consent_rule_domain_name_ins BEFORE INSERT ON consent_rule
WHEN NEW.domain_name IS NOT NULL AND NEW.domain_name NOT IN ('PURCHASE','RESERVATION','DOCTOR','PERSONAL_HEALTH','RETAIL','BANKING','FHIR','QBO','CREDIT_KARMA','INSURANCE') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: consent_rule.domain_name'); END;
CREATE TRIGGER IF NOT EXISTS chk_consent_rule_domain_name_upd BEFORE UPDATE OF domain_name ON consent_rule
WHEN NEW.domain_name IS NOT NULL AND NEW.domain_name NOT IN ('PURCHASE','RESERVATION','DOCTOR','PERSONAL_HEALTH','RETAIL','BANKING','FHIR','QBO','CREDIT_KARMA','INSURANCE') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: consent_rule.domain_name'); END;

CREATE TRIGGER IF NOT EXISTS chk_consent_rule_allow_share_ins BEFORE INSERT ON consent_rule
WHEN NEW.allow_share IS NOT NULL AND NEW.allow_share NOT IN (0,1) BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: consent_rule.allow_share'); END;
CREATE TRIGGER IF NOT EXISTS chk_consent_rule_allow_share_upd BEFORE UPDATE OF allow_share ON consent_rule
WHEN NEW.allow_share IS NOT NULL AND NEW.allow_share NOT IN (0,1) BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: consent_rule.allow_share'); END;

CREATE TRIGGER IF NOT EXISTS chk_consent_rule_minimum_required_only_ins BEFORE INSERT ON consent_rule
WHEN NEW.minimum_required_only IS NOT NULL AND NEW.minimum_required_only NOT IN (0,1) BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: consent_rule.minimum_required_only'); END;
CREATE TRIGGER IF NOT EXISTS chk_consent_rule_minimum_required_only_upd BEFORE UPDATE OF minimum_required_only ON consent_rule
WHEN NEW.minimum_required_only IS NOT NULL AND NEW.minimum_required_only NOT IN (0,1) BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: consent_rule.minimum_required_only'); END;

CREATE TRIGGER IF NOT EXISTS chk_user_domain_record_link_domain_name_ins BEFORE INSERT ON user_domain_record_link
WHEN NEW.domain_name IS NOT NULL AND NEW.domain_name NOT IN ('PURCHASE','RESERVATION','DOCTOR','PERSONAL_HEALTH','RETAIL','BANKING','FHIR','QBO','CREDIT_KARMA','INSURANCE') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: user_domain_record_link.domain_name'); END;
CREATE TRIGGER IF NOT EXISTS chk_user_domain_record_link_domain_name_upd BEFORE UPDATE OF domain_name ON user_domain_record_link
WHEN NEW.domain_name IS NOT NULL AND NEW.domain_name NOT IN ('PURCHASE','RESERVATION','DOCTOR','PERSONAL_HEALTH','RETAIL','BANKING','FHIR','QBO','CREDIT_KARMA','INSURANCE') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: user_domain_record_link.domain_name'); END;

CREATE TRIGGER IF NOT EXISTS chk_ai_request_log_request_domain_ins BEFORE INSERT ON ai_request_log
WHEN NEW.request_domain IS NOT NULL AND NEW.request_domain NOT IN ('PURCHASE','RESERVATION','DOCTOR','PERSONAL_HEALTH','RETAIL','BANKING','FHIR','QBO','CREDIT_KARMA','INSURANCE','GENERAL') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: ai_request_log.request_domain'); END;
CREATE TRIGGER IF NOT EXISTS chk_ai_request_log_request_domain_upd BEFORE UPDATE OF request_domain ON ai_request_log
WHEN NEW.request_domain IS NOT NULL AND NEW.request_domain NOT IN ('PURCHASE','RESERVATION','DOCTOR','PERSONAL_HEALTH','RETAIL','BANKING','FHIR','QBO','CREDIT_KARMA','INSURANCE','GENERAL') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: ai_request_log.request_domain'); END;

CREATE TRIGGER IF NOT EXISTS chk_ai_request_log_ai_decision_ins BEFORE INSERT ON ai_request_log
WHEN NEW.ai_decision IS NOT NULL AND NEW.ai_decision NOT IN ('APPROVE','DENY','ASK_USER','MASK','MINIMIZE') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: ai_request_log.ai_decision'); END;
CREATE TRIGGER IF NOT EXISTS chk_ai_request_log_ai_decision_upd BEFORE UPDATE OF ai_decision ON ai_request_log
WHEN NEW.ai_decision IS NOT NULL AND NEW.ai_decision NOT IN ('APPROVE','DENY','ASK_USER','MASK','MINIMIZE') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: ai_request_log.ai_decision'); END;

CREATE TRIGGER IF NOT EXISTS chk_purchase_order_purchase_status_ins BEFORE INSERT ON purchase_order
WHEN NEW.purchase_status IS NOT NULL AND NEW.purchase_status NOT IN ('PENDING','COMPLETED','CANCELLED','RETURNED','REFUNDED') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: purchase_order.purchase_status'); END;
CREATE TRIGGER IF NOT EXISTS chk_purchase_order_purchase_status_upd BEFORE UPDATE OF purchase_status ON purchase_order
WHEN NEW.purchase_status IS NOT NULL AND NEW.purchase_status NOT IN ('PENDING','COMPLETED','CANCELLED','RETURNED','REFUNDED') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: purchase_order.purchase_status'); END;

CREATE TRIGGER IF NOT EXISTS chk_reservation_reservation_type_ins BEFORE INSERT ON reservation
WHEN NEW.reservation_type IS NOT NULL AND NEW.reservation_type NOT IN ('MEDICAL','RESTAURANT','HOTEL','TRAVEL','SERVICE','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: reservation.reservation_type'); END;
CREATE TRIGGER IF NOT EXISTS chk_reservation_reservation_type_upd BEFORE UPDATE OF reservation_type ON reservation
WHEN NEW.reservation_type IS NOT NULL AND NEW.reservation_type NOT IN ('MEDICAL','RESTAURANT','HOTEL','TRAVEL','SERVICE','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: reservation.reservation_type'); END;

CREATE TRIGGER IF NOT EXISTS chk_reservation_reservation_status_ins BEFORE INSERT ON reservation
WHEN NEW.reservation_status IS NOT NULL AND NEW.reservation_status NOT IN ('REQUESTED','BOOKED','CHECKED_IN','COMPLETED','CANCELLED','NO_SHOW') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: reservation.reservation_status'); END;
CREATE TRIGGER IF NOT EXISTS chk_reservation_reservation_status_upd BEFORE UPDATE OF reservation_status ON reservation
WHEN NEW.reservation_status IS NOT NULL AND NEW.reservation_status NOT IN ('REQUESTED','BOOKED','CHECKED_IN','COMPLETED','CANCELLED','NO_SHOW') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: reservation.reservation_status'); END;

CREATE TRIGGER IF NOT EXISTS chk_user_doctor_relationship_relationship_type_ins BEFORE INSERT ON user_doctor_relationship
WHEN NEW.relationship_type IS NOT NULL AND NEW.relationship_type NOT IN ('PRIMARY_CARE','SPECIALIST','THERAPIST','SURGEON','DENTIST','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: user_doctor_relationship.relationship_type'); END;
CREATE TRIGGER IF NOT EXISTS chk_user_doctor_relationship_relationship_type_upd BEFORE UPDATE OF relationship_type ON user_doctor_relationship
WHEN NEW.relationship_type IS NOT NULL AND NEW.relationship_type NOT IN ('PRIMARY_CARE','SPECIALIST','THERAPIST','SURGEON','DENTIST','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: user_doctor_relationship.relationship_type'); END;

CREATE TRIGGER IF NOT EXISTS chk_user_doctor_relationship_is_primary_ins BEFORE INSERT ON user_doctor_relationship
WHEN NEW.is_primary IS NOT NULL AND NEW.is_primary NOT IN (0,1) BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: user_doctor_relationship.is_primary'); END;
CREATE TRIGGER IF NOT EXISTS chk_user_doctor_relationship_is_primary_upd BEFORE UPDATE OF is_primary ON user_doctor_relationship
WHEN NEW.is_primary IS NOT NULL AND NEW.is_primary NOT IN (0,1) BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: user_doctor_relationship.is_primary'); END;

CREATE TRIGGER IF NOT EXISTS chk_doctor_visit_follow_up_required_ins BEFORE INSERT ON doctor_visit
WHEN NEW.follow_up_required IS NOT NULL AND NEW.follow_up_required NOT IN (0,1) BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: doctor_visit.follow_up_required'); END;
CREATE TRIGGER IF NOT EXISTS chk_doctor_visit_follow_up_required_upd BEFORE UPDATE OF follow_up_required ON doctor_visit
WHEN NEW.follow_up_required IS NOT NULL AND NEW.follow_up_required NOT IN (0,1) BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: doctor_visit.follow_up_required'); END;

CREATE TRIGGER IF NOT EXISTS chk_health_condition_status_ins BEFORE INSERT ON health_condition
WHEN NEW.status IS NOT NULL AND NEW.status NOT IN ('ACTIVE','RESOLVED','INACTIVE','UNKNOWN') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: health_condition.status'); END;
CREATE TRIGGER IF NOT EXISTS chk_health_condition_status_upd BEFORE UPDATE OF status ON health_condition
WHEN NEW.status IS NOT NULL AND NEW.status NOT IN ('ACTIVE','RESOLVED','INACTIVE','UNKNOWN') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: health_condition.status'); END;

CREATE TRIGGER IF NOT EXISTS chk_user_medication_status_ins BEFORE INSERT ON user_medication
WHEN NEW.status IS NOT NULL AND NEW.status NOT IN ('ACTIVE','STOPPED','PAUSED','COMPLETED','UNKNOWN') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: user_medication.status'); END;
CREATE TRIGGER IF NOT EXISTS chk_user_medication_status_upd BEFORE UPDATE OF status ON user_medication
WHEN NEW.status IS NOT NULL AND NEW.status NOT IN ('ACTIVE','STOPPED','PAUSED','COMPLETED','UNKNOWN') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: user_medication.status'); END;

CREATE TRIGGER IF NOT EXISTS chk_allergy_severity_ins BEFORE INSERT ON allergy
WHEN NEW.severity IS NOT NULL AND NEW.severity NOT IN ('MILD','MODERATE','SEVERE','UNKNOWN') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: allergy.severity'); END;
CREATE TRIGGER IF NOT EXISTS chk_allergy_severity_upd BEFORE UPDATE OF severity ON allergy
WHEN NEW.severity IS NOT NULL AND NEW.severity NOT IN ('MILD','MODERATE','SEVERE','UNKNOWN') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: allergy.severity'); END;

CREATE TRIGGER IF NOT EXISTS chk_vital_sign_vital_type_ins BEFORE INSERT ON vital_sign
WHEN NEW.vital_type IS NOT NULL AND NEW.vital_type NOT IN ('BLOOD_PRESSURE','HEART_RATE','WEIGHT','HEIGHT','TEMPERATURE','OXYGEN_SATURATION','GLUCOSE','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: vital_sign.vital_type'); END;
CREATE TRIGGER IF NOT EXISTS chk_vital_sign_vital_type_upd BEFORE UPDATE OF vital_type ON vital_sign
WHEN NEW.vital_type IS NOT NULL AND NEW.vital_type NOT IN ('BLOOD_PRESSURE','HEART_RATE','WEIGHT','HEIGHT','TEMPERATURE','OXYGEN_SATURATION','GLUCOSE','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: vital_sign.vital_type'); END;

CREATE TRIGGER IF NOT EXISTS chk_bank_account_account_type_ins BEFORE INSERT ON bank_account
WHEN NEW.account_type IS NOT NULL AND NEW.account_type NOT IN ('CHECKING','SAVINGS','CREDIT_CARD','LOAN','INVESTMENT','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: bank_account.account_type'); END;
CREATE TRIGGER IF NOT EXISTS chk_bank_account_account_type_upd BEFORE UPDATE OF account_type ON bank_account
WHEN NEW.account_type IS NOT NULL AND NEW.account_type NOT IN ('CHECKING','SAVINGS','CREDIT_CARD','LOAN','INVESTMENT','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: bank_account.account_type'); END;

CREATE TRIGGER IF NOT EXISTS chk_banking_transaction_transaction_type_ins BEFORE INSERT ON banking_transaction
WHEN NEW.transaction_type IS NOT NULL AND NEW.transaction_type NOT IN ('DEBIT','CREDIT','TRANSFER','FEE','INTEREST','PAYMENT','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: banking_transaction.transaction_type'); END;
CREATE TRIGGER IF NOT EXISTS chk_banking_transaction_transaction_type_upd BEFORE UPDATE OF transaction_type ON banking_transaction
WHEN NEW.transaction_type IS NOT NULL AND NEW.transaction_type NOT IN ('DEBIT','CREDIT','TRANSFER','FEE','INTEREST','PAYMENT','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: banking_transaction.transaction_type'); END;

CREATE TRIGGER IF NOT EXISTS chk_fhir_resource_link_link_type_ins BEFORE INSERT ON fhir_resource_link
WHEN NEW.link_type IS NOT NULL AND NEW.link_type NOT IN ('SOURCE_OF','DERIVED_FROM','MATCHED_TO','REFERENCE') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: fhir_resource_link.link_type'); END;
CREATE TRIGGER IF NOT EXISTS chk_fhir_resource_link_link_type_upd BEFORE UPDATE OF link_type ON fhir_resource_link
WHEN NEW.link_type IS NOT NULL AND NEW.link_type NOT IN ('SOURCE_OF','DERIVED_FROM','MATCHED_TO','REFERENCE') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: fhir_resource_link.link_type'); END;

CREATE TRIGGER IF NOT EXISTS chk_qbo_account_active_ins BEFORE INSERT ON qbo_account
WHEN NEW.active IS NOT NULL AND NEW.active NOT IN (0,1) BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: qbo_account.active'); END;
CREATE TRIGGER IF NOT EXISTS chk_qbo_account_active_upd BEFORE UPDATE OF active ON qbo_account
WHEN NEW.active IS NOT NULL AND NEW.active NOT IN (0,1) BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: qbo_account.active'); END;

CREATE TRIGGER IF NOT EXISTS chk_qbo_customer_active_ins BEFORE INSERT ON qbo_customer
WHEN NEW.active IS NOT NULL AND NEW.active NOT IN (0,1) BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: qbo_customer.active'); END;
CREATE TRIGGER IF NOT EXISTS chk_qbo_customer_active_upd BEFORE UPDATE OF active ON qbo_customer
WHEN NEW.active IS NOT NULL AND NEW.active NOT IN (0,1) BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: qbo_customer.active'); END;

CREATE TRIGGER IF NOT EXISTS chk_qbo_vendor_active_ins BEFORE INSERT ON qbo_vendor
WHEN NEW.active IS NOT NULL AND NEW.active NOT IN (0,1) BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: qbo_vendor.active'); END;
CREATE TRIGGER IF NOT EXISTS chk_qbo_vendor_active_upd BEFORE UPDATE OF active ON qbo_vendor
WHEN NEW.active IS NOT NULL AND NEW.active NOT IN (0,1) BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: qbo_vendor.active'); END;

CREATE TRIGGER IF NOT EXISTS chk_qbo_transaction_transaction_type_ins BEFORE INSERT ON qbo_transaction
WHEN NEW.transaction_type IS NOT NULL AND NEW.transaction_type NOT IN ('INVOICE','BILL','PAYMENT','EXPENSE','JOURNAL_ENTRY','SALES_RECEIPT','PURCHASE','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: qbo_transaction.transaction_type'); END;
CREATE TRIGGER IF NOT EXISTS chk_qbo_transaction_transaction_type_upd BEFORE UPDATE OF transaction_type ON qbo_transaction
WHEN NEW.transaction_type IS NOT NULL AND NEW.transaction_type NOT IN ('INVOICE','BILL','PAYMENT','EXPENSE','JOURNAL_ENTRY','SALES_RECEIPT','PURCHASE','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: qbo_transaction.transaction_type'); END;

CREATE TRIGGER IF NOT EXISTS chk_credit_karma_profile_profile_status_ins BEFORE INSERT ON credit_karma_profile
WHEN NEW.profile_status IS NOT NULL AND NEW.profile_status NOT IN ('ACTIVE','INACTIVE','CLOSED','UNKNOWN') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: credit_karma_profile.profile_status'); END;
CREATE TRIGGER IF NOT EXISTS chk_credit_karma_profile_profile_status_upd BEFORE UPDATE OF profile_status ON credit_karma_profile
WHEN NEW.profile_status IS NOT NULL AND NEW.profile_status NOT IN ('ACTIVE','INACTIVE','CLOSED','UNKNOWN') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: credit_karma_profile.profile_status'); END;

CREATE TRIGGER IF NOT EXISTS chk_credit_bureau_bureau_name_ins BEFORE INSERT ON credit_bureau
WHEN NEW.bureau_name IS NOT NULL AND NEW.bureau_name NOT IN ('TRANSUNION','EQUIFAX','EXPERIAN','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: credit_bureau.bureau_name'); END;
CREATE TRIGGER IF NOT EXISTS chk_credit_bureau_bureau_name_upd BEFORE UPDATE OF bureau_name ON credit_bureau
WHEN NEW.bureau_name IS NOT NULL AND NEW.bureau_name NOT IN ('TRANSUNION','EQUIFAX','EXPERIAN','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: credit_bureau.bureau_name'); END;

CREATE TRIGGER IF NOT EXISTS chk_credit_account_type_account_type_name_ins BEFORE INSERT ON credit_account_type
WHEN NEW.account_type_name IS NOT NULL AND NEW.account_type_name NOT IN ('CREDIT_CARD','MORTGAGE','AUTO_LOAN','STUDENT_LOAN','PERSONAL_LOAN','COLLECTION','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: credit_account_type.account_type_name'); END;
CREATE TRIGGER IF NOT EXISTS chk_credit_account_type_account_type_name_upd BEFORE UPDATE OF account_type_name ON credit_account_type
WHEN NEW.account_type_name IS NOT NULL AND NEW.account_type_name NOT IN ('CREDIT_CARD','MORTGAGE','AUTO_LOAN','STUDENT_LOAN','PERSONAL_LOAN','COLLECTION','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: credit_account_type.account_type_name'); END;

CREATE TRIGGER IF NOT EXISTS chk_credit_report_account_account_status_ins BEFORE INSERT ON credit_report_account
WHEN NEW.account_status IS NOT NULL AND NEW.account_status NOT IN ('OPEN','CLOSED','DELINQUENT','COLLECTION','UNKNOWN') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: credit_report_account.account_status'); END;
CREATE TRIGGER IF NOT EXISTS chk_credit_report_account_account_status_upd BEFORE UPDATE OF account_status ON credit_report_account
WHEN NEW.account_status IS NOT NULL AND NEW.account_status NOT IN ('OPEN','CLOSED','DELINQUENT','COLLECTION','UNKNOWN') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: credit_report_account.account_status'); END;

CREATE TRIGGER IF NOT EXISTS chk_credit_inquiry_inquiry_type_ins BEFORE INSERT ON credit_inquiry
WHEN NEW.inquiry_type IS NOT NULL AND NEW.inquiry_type NOT IN ('HARD','SOFT','UNKNOWN') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: credit_inquiry.inquiry_type'); END;
CREATE TRIGGER IF NOT EXISTS chk_credit_inquiry_inquiry_type_upd BEFORE UPDATE OF inquiry_type ON credit_inquiry
WHEN NEW.inquiry_type IS NOT NULL AND NEW.inquiry_type NOT IN ('HARD','SOFT','UNKNOWN') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: credit_inquiry.inquiry_type'); END;

CREATE TRIGGER IF NOT EXISTS chk_credit_score_factor_result_factor_rating_ins BEFORE INSERT ON credit_score_factor_result
WHEN NEW.factor_rating IS NOT NULL AND NEW.factor_rating NOT IN ('EXCELLENT','GOOD','FAIR','POOR','UNKNOWN') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: credit_score_factor_result.factor_rating'); END;
CREATE TRIGGER IF NOT EXISTS chk_credit_score_factor_result_factor_rating_upd BEFORE UPDATE OF factor_rating ON credit_score_factor_result
WHEN NEW.factor_rating IS NOT NULL AND NEW.factor_rating NOT IN ('EXCELLENT','GOOD','FAIR','POOR','UNKNOWN') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: credit_score_factor_result.factor_rating'); END;

CREATE TRIGGER IF NOT EXISTS chk_credit_recommendation_recommendation_type_ins BEFORE INSERT ON credit_recommendation
WHEN NEW.recommendation_type IS NOT NULL AND NEW.recommendation_type NOT IN ('CARD','LOAN','INSURANCE','SAVINGS','CREDIT_ACTION','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: credit_recommendation.recommendation_type'); END;
CREATE TRIGGER IF NOT EXISTS chk_credit_recommendation_recommendation_type_upd BEFORE UPDATE OF recommendation_type ON credit_recommendation
WHEN NEW.recommendation_type IS NOT NULL AND NEW.recommendation_type NOT IN ('CARD','LOAN','INSURANCE','SAVINGS','CREDIT_ACTION','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: credit_recommendation.recommendation_type'); END;

CREATE TRIGGER IF NOT EXISTS chk_insurance_provider_provider_type_ins BEFORE INSERT ON insurance_provider
WHEN NEW.provider_type IS NOT NULL AND NEW.provider_type NOT IN ('CARRIER','AGENCY','BROKER','TPA','MARKETPLACE','GOVERNMENT','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: insurance_provider.provider_type'); END;
CREATE TRIGGER IF NOT EXISTS chk_insurance_provider_provider_type_upd BEFORE UPDATE OF provider_type ON insurance_provider
WHEN NEW.provider_type IS NOT NULL AND NEW.provider_type NOT IN ('CARRIER','AGENCY','BROKER','TPA','MARKETPLACE','GOVERNMENT','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: insurance_provider.provider_type'); END;

CREATE TRIGGER IF NOT EXISTS chk_insurance_plan_network_type_ins BEFORE INSERT ON insurance_plan
WHEN NEW.network_type IS NOT NULL AND NEW.network_type NOT IN ('HMO','PPO','EPO','POS','HDHP','INDEMNITY','MEDICARE_ADVANTAGE','MEDICAID_MANAGED_CARE','OTHER','UNKNOWN') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: insurance_plan.network_type'); END;
CREATE TRIGGER IF NOT EXISTS chk_insurance_plan_network_type_upd BEFORE UPDATE OF network_type ON insurance_plan
WHEN NEW.network_type IS NOT NULL AND NEW.network_type NOT IN ('HMO','PPO','EPO','POS','HDHP','INDEMNITY','MEDICARE_ADVANTAGE','MEDICAID_MANAGED_CARE','OTHER','UNKNOWN') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: insurance_plan.network_type'); END;

CREATE TRIGGER IF NOT EXISTS chk_insurance_plan_metal_level_ins BEFORE INSERT ON insurance_plan
WHEN NEW.metal_level IS NOT NULL AND NEW.metal_level NOT IN ('BRONZE','SILVER','GOLD','PLATINUM','CATASTROPHIC','NOT_APPLICABLE','UNKNOWN') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: insurance_plan.metal_level'); END;
CREATE TRIGGER IF NOT EXISTS chk_insurance_plan_metal_level_upd BEFORE UPDATE OF metal_level ON insurance_plan
WHEN NEW.metal_level IS NOT NULL AND NEW.metal_level NOT IN ('BRONZE','SILVER','GOLD','PLATINUM','CATASTROPHIC','NOT_APPLICABLE','UNKNOWN') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: insurance_plan.metal_level'); END;

CREATE TRIGGER IF NOT EXISTS chk_insurance_policy_policy_status_ins BEFORE INSERT ON insurance_policy
WHEN NEW.policy_status IS NOT NULL AND NEW.policy_status NOT IN ('PENDING','ACTIVE','LAPSED','CANCELLED','EXPIRED','TERMINATED','UNKNOWN') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: insurance_policy.policy_status'); END;
CREATE TRIGGER IF NOT EXISTS chk_insurance_policy_policy_status_upd BEFORE UPDATE OF policy_status ON insurance_policy
WHEN NEW.policy_status IS NOT NULL AND NEW.policy_status NOT IN ('PENDING','ACTIVE','LAPSED','CANCELLED','EXPIRED','TERMINATED','UNKNOWN') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: insurance_policy.policy_status'); END;

CREATE TRIGGER IF NOT EXISTS chk_insurance_member_relationship_to_primary_ins BEFORE INSERT ON insurance_member
WHEN NEW.relationship_to_primary IS NOT NULL AND NEW.relationship_to_primary NOT IN ('SELF','SPOUSE','CHILD','DEPENDENT','PARENT','OTHER','UNKNOWN') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: insurance_member.relationship_to_primary'); END;
CREATE TRIGGER IF NOT EXISTS chk_insurance_member_relationship_to_primary_upd BEFORE UPDATE OF relationship_to_primary ON insurance_member
WHEN NEW.relationship_to_primary IS NOT NULL AND NEW.relationship_to_primary NOT IN ('SELF','SPOUSE','CHILD','DEPENDENT','PARENT','OTHER','UNKNOWN') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: insurance_member.relationship_to_primary'); END;

CREATE TRIGGER IF NOT EXISTS chk_insurance_premium_payment_status_ins BEFORE INSERT ON insurance_premium
WHEN NEW.payment_status IS NOT NULL AND NEW.payment_status NOT IN ('DUE','PAID','PARTIAL','LATE','WAIVED','CANCELLED') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: insurance_premium.payment_status'); END;
CREATE TRIGGER IF NOT EXISTS chk_insurance_premium_payment_status_upd BEFORE UPDATE OF payment_status ON insurance_premium
WHEN NEW.payment_status IS NOT NULL AND NEW.payment_status NOT IN ('DUE','PAID','PARTIAL','LATE','WAIVED','CANCELLED') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: insurance_premium.payment_status'); END;

CREATE TRIGGER IF NOT EXISTS chk_insurance_claim_claim_type_ins BEFORE INSERT ON insurance_claim
WHEN NEW.claim_type IS NOT NULL AND NEW.claim_type NOT IN ('MEDICAL','DENTAL','VISION','PHARMACY','AUTO','HOME','LIFE','DISABILITY','LONG_TERM_CARE','TRAVEL','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: insurance_claim.claim_type'); END;
CREATE TRIGGER IF NOT EXISTS chk_insurance_claim_claim_type_upd BEFORE UPDATE OF claim_type ON insurance_claim
WHEN NEW.claim_type IS NOT NULL AND NEW.claim_type NOT IN ('MEDICAL','DENTAL','VISION','PHARMACY','AUTO','HOME','LIFE','DISABILITY','LONG_TERM_CARE','TRAVEL','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: insurance_claim.claim_type'); END;

CREATE TRIGGER IF NOT EXISTS chk_insurance_claim_claim_status_ins BEFORE INSERT ON insurance_claim
WHEN NEW.claim_status IS NOT NULL AND NEW.claim_status NOT IN ('DRAFT','SUBMITTED','IN_REVIEW','APPROVED','DENIED','PAID','CLOSED','APPEALED','UNKNOWN') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: insurance_claim.claim_status'); END;
CREATE TRIGGER IF NOT EXISTS chk_insurance_claim_claim_status_upd BEFORE UPDATE OF claim_status ON insurance_claim
WHEN NEW.claim_status IS NOT NULL AND NEW.claim_status NOT IN ('DRAFT','SUBMITTED','IN_REVIEW','APPROVED','DENIED','PAID','CLOSED','APPEALED','UNKNOWN') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: insurance_claim.claim_status'); END;

CREATE TRIGGER IF NOT EXISTS chk_insurance_document_document_type_ins BEFORE INSERT ON insurance_document
WHEN NEW.document_type IS NOT NULL AND NEW.document_type NOT IN ('POLICY_CARD','DECLARATION_PAGE','EOB','CLAIM_FORM','BILL','AUTHORIZATION','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: insurance_document.document_type'); END;
CREATE TRIGGER IF NOT EXISTS chk_insurance_document_document_type_upd BEFORE UPDATE OF document_type ON insurance_document
WHEN NEW.document_type IS NOT NULL AND NEW.document_type NOT IN ('POLICY_CARD','DECLARATION_PAGE','EOB','CLAIM_FORM','BILL','AUTHORIZATION','OTHER') BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: insurance_document.document_type'); END;

-- insurance_document must belong to a policy or a claim
CREATE TRIGGER IF NOT EXISTS rule_insurance_document_ins BEFORE INSERT ON insurance_document
WHEN NEW.insurance_policy_id IS NULL AND NEW.insurance_claim_id IS NULL BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: insurance_document row rule'); END;
CREATE TRIGGER IF NOT EXISTS rule_insurance_document_upd BEFORE UPDATE ON insurance_document
WHEN NEW.insurance_policy_id IS NULL AND NEW.insurance_claim_id IS NULL BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: insurance_document row rule'); END;

-- =========================================================
-- REFERENCE / SEED DATA
-- =========================================================

INSERT OR IGNORE INTO fhir_resource_type(resource_type) VALUES
    ('Patient'),('Practitioner'),('Organization'),('Encounter'),('Condition'),
    ('Observation'),('MedicationRequest'),('AllergyIntolerance'),('Procedure'),
    ('DiagnosticReport'),('DocumentReference'),('Coverage'),('Claim'),
    ('ExplanationOfBenefit');

INSERT OR IGNORE INTO credit_bureau(bureau_name) VALUES
    ('TRANSUNION'),('EQUIFAX'),('EXPERIAN'),('OTHER');

INSERT OR IGNORE INTO credit_account_type(account_type_name) VALUES
    ('CREDIT_CARD'),('MORTGAGE'),('AUTO_LOAN'),('STUDENT_LOAN'),
    ('PERSONAL_LOAN'),('COLLECTION'),('OTHER');

INSERT OR IGNORE INTO credit_factor(factor_name, factor_description) VALUES
    ('PAYMENT_HISTORY', 'On-time and late payment pattern'),
    ('CREDIT_UTILIZATION', 'Percentage of revolving credit limit currently used'),
    ('CREDIT_AGE', 'Age of credit history'),
    ('TOTAL_ACCOUNTS', 'Number and mix of credit accounts'),
    ('HARD_INQUIRIES', 'Recent hard credit checks'),
    ('DEROGATORY_MARKS', 'Collections, bankruptcies, or other negative marks');

INSERT OR IGNORE INTO insurance_policy_type(policy_type_name, policy_type_description) VALUES
    ('HEALTH', 'Medical health insurance'),
    ('DENTAL', 'Dental insurance'),
    ('VISION', 'Vision insurance'),
    ('PHARMACY', 'Prescription drug coverage'),
    ('LIFE', 'Life insurance'),
    ('AUTO', 'Auto insurance'),
    ('HOME', 'Homeowners or renters insurance'),
    ('DISABILITY', 'Short-term or long-term disability insurance'),
    ('LONG_TERM_CARE', 'Long-term care insurance'),
    ('TRAVEL', 'Travel insurance'),
    ('OTHER', 'Other insurance policy type');

INSERT OR IGNORE INTO insurance_coverage_category(category_name, category_description) VALUES
    ('PREVENTIVE_CARE', 'Preventive services and screenings'),
    ('PRIMARY_CARE', 'Primary care office visits'),
    ('SPECIALIST', 'Specialist care'),
    ('HOSPITAL', 'Hospital inpatient or outpatient coverage'),
    ('EMERGENCY', 'Emergency room or urgent care'),
    ('PRESCRIPTION', 'Prescription drug benefits'),
    ('DENTAL_BASIC', 'Basic dental care'),
    ('DENTAL_MAJOR', 'Major dental care'),
    ('VISION_EXAM', 'Routine eye exam'),
    ('AUTO_COLLISION', 'Auto collision coverage'),
    ('AUTO_LIABILITY', 'Auto liability coverage'),
    ('HOME_PROPERTY', 'Home property coverage'),
    ('LIFE_BENEFIT', 'Life insurance death benefit'),
    ('OTHER', 'Other coverage category');

INSERT INTO credit_score_model(model_name, model_version, score_min, score_max)
SELECT 'VANTAGESCORE', '3.0', 300, 850
WHERE NOT EXISTS (SELECT 1 FROM credit_score_model WHERE model_name = 'VANTAGESCORE' AND model_version = '3.0');

INSERT INTO credit_score_model(model_name, model_version, score_min, score_max)
SELECT 'FICO', NULL, 300, 850
WHERE NOT EXISTS (SELECT 1 FROM credit_score_model WHERE model_name = 'FICO' AND model_version IS NULL);
