require "spec_helper"
require_relative "graphql_helper"

describe "usage rules" do
  let(:user) { FactoryBot.create(:user) }
  let(:rules) { "Para todos los espacios\n• Respeta tu horario\n• No comas" }

  def set_rules(text)
    database[:settings].update(usage_rules: text)
  end

  def to_accept(user, user_id: nil)
    q = <<-GRAPHQL
      query($userId: UUID) {
        currentUser(userId: $userId) { usageRulesToAccept }
      }
    GRAPHQL
    result = query(q, user.id, {userId: user_id}.compact)
    expect(result).not_to include(:errors)
    result.dig(:data, :currentUser, :usageRulesToAccept)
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

  it "asks nothing without a text" do
    [nil, "", " \n "].each do |text|
      set_rules(text)
      expect(to_accept(user)).to be_nil
    end
  end

  it "asks once per person and keeps the accepted text" do
    set_rules(rules)
    other = FactoryBot.create(:user)
    expect(to_accept(user)).to eq rules
    2.times { expect(accept(user, rules)).to be_nil }
    expect(to_accept(user)).to be_nil
    expect(to_accept(other)).to eq rules
    expect(acceptances.select_map([:user_id, :rules])).to eq [[user.id, rules]]
  end

  it "asks again when the text changes" do
    set_rules(rules)
    accept(user, rules)
    set_rules("Otras normas")
    expect(to_accept(user)).to eq "Otras normas"
    set_rules(rules)
    expect(to_accept(user)).to be_nil
  end

  it "does not record a text that is no longer the current one" do
    set_rules("Otras normas")
    expect(accept(user, rules)).to eq "Otras normas"
    expect(acceptances.count).to eq 0
  end

  it "asks the person, not the delegation" do
    set_rules(rules)
    delegation = FactoryBot.create(:delegation, responsible: user)
    accept(user, rules)
    expect(to_accept(user, user_id: delegation.id)).to be_nil
  end
end
