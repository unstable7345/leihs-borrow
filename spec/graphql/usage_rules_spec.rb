require "spec_helper"
require_relative "graphql_helper"

describe "usage rules" do
  let(:user) { FactoryBot.create(:user) }
  let(:rules) { "Para todos los espacios\n• Respeta tu horario\n• No comas" }

  def set_rules(text)
    database[:settings].update(usage_rules: text)
  end

  def rules_for(user, user_id: nil)
    q = <<-GRAPHQL
      query($userId: UUID) {
        currentUser(userId: $userId) { usageRules }
      }
    GRAPHQL
    result = query(q, user.id, {userId: user_id}.compact)
    expect(result).not_to include(:errors)
    result.dig(:data, :currentUser, :usageRules)
  end

  def accept(user, text)
    q = "mutation($rules: String!) { acceptUsageRules(rules: $rules) }"
    result = query(q, user.id, {rules: text})
    expect(result).not_to include(:errors)
    result.dig(:data, :acceptUsageRules)
  end

  def acceptances
    database[:usage_rules_acceptances]
  end

  before { FactoryBot.create(:settings) if database[:settings].empty? }

  it "are null without a text" do
    [nil, "", " \n "].each do |text|
      set_rules(text)
      expect(rules_for(user)).to be_nil
    end
  end

  it "are asked on every visit, keeping the first acceptance of each text" do
    set_rules(rules)
    2.times do
      expect(rules_for(user)).to eq rules
      expect(accept(user, rules)).to be_nil
    end
    expect(rules_for(user)).to eq rules
    expect(acceptances.select_map([:user_id, :rules])).to eq [[user.id, rules]]

    set_rules("Otras normas")
    accept(user, "Otras normas")
    expect(acceptances.select_map(:rules)).to match_array [rules, "Otras normas"]
  end

  it "do not record a text that is no longer the current one" do
    set_rules("Otras normas")
    expect(accept(user, rules)).to eq "Otras normas"
    expect(acceptances.count).to eq 0
  end

  it "are the same when acting for a delegation" do
    set_rules(rules)
    delegation = FactoryBot.create(:delegation, responsible: user)
    expect(rules_for(user, user_id: delegation.id)).to eq rules
  end
end
